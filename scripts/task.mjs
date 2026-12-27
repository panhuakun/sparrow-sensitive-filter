#!/usr/bin/env node
/**
 * AI 并行任务隔离脚本（单人 + AI 协作开发制度指南 第 5 章 / 附录 E）
 *
 * 一个任务 = 一个 git worktree + 一套独占端口 + 一份注册表条目。
 *
 * 为什么端口冲突必须响亮失败：静默换一个端口会让人误以为「改动跑在我知道的那个实例上」，
 * 实际监听端口却对不上 —— 这是并行开发里最贵的一类故障，而且从现象里反推不出来。
 * 所以本脚本只做两件事：端口可用就分配，不可用就带原因退出，从不自动改端口。
 *
 * 只用 Node 内置模块，不新增任何依赖：脚本要能在任何工作树里直接跑，
 * 装依赖失败时隔离机制就跟着失效，那还不如没有。
 */

import { spawn, spawnSync } from 'node:child_process'
import { existsSync, readFileSync, writeFileSync } from 'node:fs'
import net from 'node:net'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const SCRIPT_PATH = fileURLToPath(import.meta.url)
const DEFAULT_ROOT = path.resolve(path.dirname(SCRIPT_PATH), '..')
const REGISTRY_FILENAME = '.task-registry.json'
const WORKTREE_DIRNAME = '.worktrees'
const BRANCH_PREFIX = 'task/'
const DEFAULT_PORT_BASE = 8786
const TASK_NAME_PATTERN = /^[A-Za-z0-9][A-Za-z0-9._-]*$/
const PORT_NAME_PATTERN = /^[A-Za-z][A-Za-z0-9_-]*$/

/** 运行时错误：message 是真实原因，nextStep 是人可以直接照做的下一步 */
class TaskError extends Error {
  constructor(message, nextStep) {
    super(message)
    this.name = 'TaskError'
    this.nextStep = nextStep
  }
}

/** 用法错误（参数写错），退出码与运行时错误区分开，便于脚本化调用方判断 */
class UsageError extends TaskError {
  constructor(message, nextStep) {
    super(message, nextStep)
    this.name = 'UsageError'
  }
}

// ---------------------------------------------------------------------------
// 参数解析
// ---------------------------------------------------------------------------

function parseArgs(argv) {
  const options = {
    root: undefined,
    portBase: undefined,
    ports: [],
    command: undefined,
    force: false,
    help: false,
  }
  const positional = []

  for (let i = 0; i < argv.length; i += 1) {
    const token = argv[i]
    switch (token) {
      case '--root':
        options.root = requireValue(argv, (i += 1), '--root')
        break
      case '--port-base':
        options.portBase = Number(requireValue(argv, (i += 1), '--port-base'))
        break
      case '--port':
        options.ports.push(requireValue(argv, (i += 1), '--port'))
        break
      case '--command':
        options.command = requireValue(argv, (i += 1), '--command')
        break
      case '--force':
        options.force = true
        break
      case '--help':
      case '-h':
        options.help = true
        break
      default:
        if (token.startsWith('-')) {
          throw new UsageError(`未知选项：${token}`, '用 node scripts/task.mjs --help 查看可用选项')
        }
        positional.push(token)
    }
  }

  return { command: positional[0], args: positional.slice(1), options }
}

function requireValue(argv, index, flag) {
  const value = argv[index]
  if (value === undefined || value.startsWith('-')) {
    throw new UsageError(`选项 ${flag} 缺少取值`, `写成 ${flag} <值>`)
  }
  return value
}

// ---------------------------------------------------------------------------
// 注册表
// ---------------------------------------------------------------------------

function registryPath(root) {
  return path.join(root, REGISTRY_FILENAME)
}

function readRegistry(root) {
  const file = registryPath(root)
  if (!existsSync(file)) {
    return { version: 1, tasks: {} }
  }
  const raw = readFileSync(file, 'utf8')
  let parsed
  try {
    parsed = JSON.parse(raw)
  } catch (error) {
    throw new TaskError(
      `注册表文件无法解析：${file}（${error.message}）`,
      '手动修复该 JSON，或删除该文件后重新 add 任务（删除会丢失任务登记信息）',
    )
  }
  if (!parsed || typeof parsed !== 'object' || typeof parsed.tasks !== 'object' || parsed.tasks === null) {
    throw new TaskError(
      `注册表文件结构不合法：${file}（缺少 tasks 对象）`,
      '手动修复该 JSON，或删除该文件后重新 add 任务',
    )
  }
  parsed.version = parsed.version ?? 1
  return parsed
}

function writeRegistry(root, registry) {
  // 只写任务元数据：分支 / 路径 / 端口 / 状态 / pid / 命令。
  // 刻意不写词库内容、密钥之类的敏感值 —— 注册表是明文文件，会被人和工具随手读到。
  writeFileSync(registryPath(root), `${JSON.stringify(registry, null, 2)}\n`, 'utf8')
}

function getEntry(registry, name) {
  const entry = registry.tasks[name]
  if (!entry) {
    const known = Object.keys(registry.tasks)
    throw new TaskError(
      `没有名为 "${name}" 的任务`,
      known.length
        ? `现有任务：${known.join('、')}；用 node scripts/task.mjs list 查看`
        : '先执行 node scripts/task.mjs add <name> 创建任务',
    )
  }
  return entry
}

// ---------------------------------------------------------------------------
// git
// ---------------------------------------------------------------------------

function git(cwd, args) {
  const result = spawnSync('git', args, { cwd, encoding: 'utf8', windowsHide: true })
  if (result.error) {
    throw new TaskError(
      `执行 git ${args.join(' ')} 失败：${result.error.message}`,
      '确认 git 已安装并在 PATH 中，然后重试',
    )
  }
  return result
}

function assertGitRepo(root) {
  const result = git(root, ['rev-parse', '--is-inside-work-tree'])
  if (result.status !== 0) {
    throw new TaskError(
      `${root} 不是 git 仓库`,
      '在 git 仓库根目录执行本脚本，或用 --root <仓库路径> 显式指定',
    )
  }
}

function branchExists(root, branch) {
  return git(root, ['show-ref', '--verify', '--quiet', `refs/heads/${branch}`]).status === 0
}

// ---------------------------------------------------------------------------
// 端口
// ---------------------------------------------------------------------------

/**
 * 试着监听一次端口，立刻关掉。
 *
 * 只 listen 一次是不够的：Windows 上服务可能只绑 127.0.0.1，也可能绑 0.0.0.0，
 * 两者判定的冲突面不同。两个地址都试一遍，任意一个 EADDRINUSE 就判定「被占用」。
 */
function tryListen(port, host) {
  return new Promise((resolve) => {
    const server = net.createServer()
    server.once('error', (error) => {
      server.removeAllListeners()
      resolve(error.code === 'EADDRINUSE')
    })
    server.listen({ port, host, exclusive: true }, () => {
      server.close(() => resolve(false))
    })
  })
}

function isPortBusy(port) {
  const hosts = ['0.0.0.0', '127.0.0.1']
  return hosts.reduce(
    (chain, host) =>
      chain.then(async (busy) => {
        if (busy) {
          return true
        }
        return tryListen(port, host)
      }),
    Promise.resolve(false),
  )
}

/**
 * 分配端口。
 *
 * 规则（对应制度指南「端口冲突必须显式失败，绝不自动换端口」）：
 *   - 端口名默认值：http（额外端口用 --port name=number 追加或覆盖）
 *   - 自动分配：从基线端口开始按需递增，**只跳过注册表里已被别的任务登记的端口**
 *   - 操作系统层面已被占用的端口：不跳过、不改端口，直接响亮失败
 *   - 显式指定的端口：同样要通过占用检测
 */
async function allocatePorts(ctx, registry, explicitPorts) {
  const reserved = new Map()
  for (const [taskName, task] of Object.entries(registry.tasks)) {
    for (const [portName, port] of Object.entries(task.ports ?? {})) {
      // 存对象而不是拼字符串：任务名允许带 '.'，拼出来的字符串再切回去会把名字截断。
      reserved.set(port, { task: taskName, portName })
    }
  }

  const assigned = {}
  const taken = new Set()

  const names = [...new Set([...Object.keys(explicitPorts), 'http'])]
  // 先定显式端口，再定自动端口 —— 反过来的话自动端口可能撞上同一次调用里的显式端口。
  for (const name of names.filter((n) => explicitPorts[n] !== undefined)) {
    const port = explicitPorts[name]
    const owner = reserved.get(port)
    if (owner) {
      throw new TaskError(
        `端口 ${port}（${name}）已被任务 "${owner.task}" 的 ${owner.portName} 端口登记占用`,
        `换一个端口，或先执行 node scripts/task.mjs remove ${owner.task} 释放端口`,
      )
    }
    if (taken.has(port)) {
      throw new TaskError(
        `端口 ${port} 被重复指定给了同一个任务的多个端口名`,
        '一个端口只能分配给一个端口名，请修改 --port 参数',
      )
    }
    if (await isPortBusy(port)) {
      throw new TaskError(
        `端口 ${port}（${name}）已被占用`,
        `释放该端口后重试，或显式指定其它端口：node scripts/task.mjs add <name> --port ${name}=<空闲端口>；本脚本不会自动改端口`,
      )
    }
    assigned[name] = port
    taken.add(port)
  }

  for (const name of names.filter((n) => explicitPorts[n] === undefined)) {
    let port = ctx.portBase
    while (reserved.has(port) || taken.has(port)) {
      port += 1
      if (port > 65535) {
        throw new TaskError(
          `从基线端口 ${ctx.portBase} 起找不到可用的 ${name} 端口`,
          '用 --port-base <起始端口> 调整基线，或显式指定 --port name=number',
        )
      }
    }
    if (await isPortBusy(port)) {
      throw new TaskError(
        `端口 ${port}（${name}）已被占用`,
        `释放该端口后重试，或显式指定其它端口：node scripts/task.mjs add <name> --port ${name}=<空闲端口>；本脚本不会自动改端口`,
      )
    }
    assigned[name] = port
    taken.add(port)
  }

  return assigned
}

// ---------------------------------------------------------------------------
// 进程
// ---------------------------------------------------------------------------

function isAlive(pid) {
  try {
    process.kill(pid, 0)
    return true
  } catch (error) {
    // EPERM：进程存在但当前用户无权发信号 —— 仍按「还活着」处理，不能当成已停。
    return error.code === 'EPERM'
  }
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

/**
 * 终止进程。
 *
 * Windows 上 PID 记的是 cmd.exe（命令经 shell 执行），只杀它会留下 node 子进程继续占端口，
 * 所以用 taskkill /T 杀整棵进程树。POSIX 上 detached 的子进程是进程组组长，按组杀。
 */
async function terminate(pid) {
  if (!isAlive(pid)) {
    return 'already-gone'
  }

  if (process.platform === 'win32') {
    spawnSync('taskkill', ['/PID', String(pid), '/T', '/F'], { stdio: 'ignore', windowsHide: true })
  } else {
    try {
      process.kill(-pid, 'SIGTERM')
    } catch {
      try {
        process.kill(pid, 'SIGTERM')
      } catch {
        /* 进程已退出 */
      }
    }
  }

  for (let i = 0; i < 30; i += 1) {
    await sleep(100)
    if (!isAlive(pid)) {
      return 'terminated'
    }
  }

  if (process.platform !== 'win32') {
    try {
      process.kill(-pid, 'SIGKILL')
    } catch {
      /* 进程已退出 */
    }
    await sleep(300)
    if (!isAlive(pid)) {
      return 'killed'
    }
  }

  throw new TaskError(
    `进程 ${pid} 未能终止`,
    '手动结束该进程（进程管理器或 kill）后重试',
  )
}

// ---------------------------------------------------------------------------
// 子命令
// ---------------------------------------------------------------------------

function parseExplicitPorts(rawPorts) {
  const explicit = {}
  for (const raw of rawPorts) {
    const index = raw.indexOf('=')
    if (index <= 0) {
      throw new UsageError(
        `--port 参数格式错误：${raw}`,
        '写成 --port <端口名>=<端口号>，例如 --port http=8686',
      )
    }
    const name = raw.slice(0, index)
    const port = Number(raw.slice(index + 1))
    if (!PORT_NAME_PATTERN.test(name)) {
      throw new UsageError(`端口名不合法：${name}`, '端口名用字母开头的字母/数字/下划线/短横线，例如 http、vite')
    }
    if (!Number.isInteger(port) || port < 1 || port > 65535) {
      throw new UsageError(`端口号不合法：${raw.slice(index + 1)}`, '端口号必须是 1~65535 的整数')
    }
    explicit[name] = port
  }
  return explicit
}

async function cmdAdd(ctx, args, options) {
  const name = args[0]
  if (!name) {
    throw new UsageError('缺少任务名', '用法：node scripts/task.mjs add <name>')
  }
  if (!TASK_NAME_PATTERN.test(name)) {
    throw new UsageError(
      `任务名不合法：${name}`,
      '任务名用字母/数字开头，可含 . _ -，例如 feature-x',
    )
  }

  assertGitRepo(ctx.root)
  const registry = readRegistry(ctx.root)
  if (registry.tasks[name]) {
    throw new TaskError(
      `任务 "${name}" 已存在`,
      `先执行 node scripts/task.mjs remove ${name} 清理，或换一个任务名`,
    )
  }

  const branch = `${BRANCH_PREFIX}${name}`
  if (branchExists(ctx.root, branch)) {
    throw new TaskError(
      `分支 "${branch}" 已存在`,
      `先删除该分支（git branch -D ${branch}），或换一个任务名`,
    )
  }

  const worktreePath = path.join(ctx.root, WORKTREE_DIRNAME, name)
  if (existsSync(worktreePath)) {
    throw new TaskError(
      `worktree 目录已存在：${worktreePath}`,
      `手动删除该目录，或换一个任务名`,
    )
  }

  // 端口先分配后建 worktree：端口冲突时不会留下一个半成品 worktree。
  const explicitPorts = parseExplicitPorts(options.ports)
  const ports = await allocatePorts(ctx, registry, explicitPorts)

  const addResult = git(ctx.root, ['worktree', 'add', '-b', branch, worktreePath])
  if (addResult.status !== 0) {
    throw new TaskError(
      `创建 worktree 失败：${(addResult.stderr || addResult.stdout || '').trim()}`,
      `手动执行 git worktree add -b ${branch} "${worktreePath}" 查看详细原因`,
    )
  }

  const entry = {
    branch,
    worktree: worktreePath,
    ports,
    state: 'created',
    pid: null,
    command: options.command ?? '',
    createdAt: new Date().toISOString(),
  }
  registry.tasks[name] = entry
  writeRegistry(ctx.root, registry)

  console.log(`已创建任务 "${name}"`)
  console.log(`  分支     : ${branch}`)
  console.log(`  worktree : ${worktreePath}`)
  console.log(
    `  端口     : ${Object.entries(ports)
      .map(([portName, port]) => `${portName}=${port}`)
      .join(', ')}`,
  )
  console.log(`下一步：cd "${worktreePath}" 然后在分支 ${branch} 上开工`)
}

function cmdList(ctx) {
  const registry = readRegistry(ctx.root)
  const names = Object.keys(registry.tasks)
  if (names.length === 0) {
    console.log('当前没有登记的任务。')
    console.log('新增：node scripts/task.mjs add <name>')
    return
  }

  const rows = names.map((name) => {
    const task = registry.tasks[name]
    const portText = Object.entries(task.ports ?? {})
      .map(([portName, port]) => `${portName}=${port}`)
      .join(', ')
    return {
      名称: name,
      分支: task.branch ?? '',
      worktree: task.worktree ?? '',
      端口: portText,
      状态: task.state ?? 'unknown',
      PID: task.pid ? String(task.pid) : '-',
    }
  })

  printTable(['名称', '分支', 'worktree', '端口', '状态', 'PID'], rows)
}

function printTable(headers, rows) {
  const widths = headers.map((header, column) =>
    Math.max(header.length, ...rows.map((row) => String(row[header]).length)),
  )
  const line = (cells) =>
    cells
      .map((cell, column) => String(cell).padEnd(widths[column]))
      .join('  ')
      .trimEnd()
  console.log(line(headers))
  console.log(widths.map((width) => '-'.repeat(width)).join('  '))
  for (const row of rows) {
    console.log(line(headers.map((header) => row[header])))
  }
}

async function cmdStart(ctx, args, options) {
  const name = args[0]
  if (!name) {
    throw new UsageError('缺少任务名', '用法：node scripts/task.mjs start <name>')
  }
  const registry = readRegistry(ctx.root)
  const entry = getEntry(registry, name)

  const command = options.command ?? entry.command ?? ''
  if (!command) {
    throw new TaskError(
      `任务 "${name}" 未配置运行态命令`,
      `设置命令：node scripts/task.mjs add ${name} --command "<命令>"，或本次临时指定：node scripts/task.mjs start ${name} --command "<命令>"`,
    )
  }

  if (entry.pid && isAlive(entry.pid)) {
    throw new TaskError(
      `任务 "${name}" 已在运行（pid ${entry.pid}）`,
      `先执行 node scripts/task.mjs stop ${name}`,
    )
  }

  if (!existsSync(entry.worktree)) {
    throw new TaskError(
      `任务 "${name}" 的 worktree 目录不存在：${entry.worktree}`,
      '先执行 node scripts/task.mjs remove ' + name + ' 清理残留，再重新 add',
    )
  }

  const child = spawn(command, {
    cwd: entry.worktree,
    detached: true,
    stdio: 'ignore',
    shell: true,
    windowsHide: true,
  })
  child.unref()

  entry.command = command
  entry.pid = child.pid ?? null
  entry.state = 'running'
  entry.startedAt = new Date().toISOString()
  writeRegistry(ctx.root, registry)

  console.log(`任务 "${name}" 已启动（pid ${entry.pid}）`)
  console.log(`  命令    : ${command}`)
  console.log(`  worktree: ${entry.worktree}`)
}

async function cmdStop(ctx, args) {
  const name = args[0]
  if (!name) {
    throw new UsageError('缺少任务名', '用法：node scripts/task.mjs stop <name>')
  }
  const registry = readRegistry(ctx.root)
  const entry = getEntry(registry, name)

  await stopEntry(entry)
  writeRegistry(ctx.root, registry)

  console.log(`任务 "${name}" 已停止（状态：${entry.state}）`)
}

/** 停掉登记的进程并把状态置为 stopped；进程已经消失视为已停，不报错 */
async function stopEntry(entry) {
  if (entry.pid) {
    if (isAlive(entry.pid)) {
      await terminate(entry.pid)
      console.log(`  已终止进程 ${entry.pid}`)
    } else {
      console.log(`  进程 ${entry.pid} 已不存在，视为已停止`)
    }
    entry.pid = null
  }
  entry.state = 'stopped'
  entry.stoppedAt = new Date().toISOString()
}

async function cmdRemove(ctx, args, options) {
  const name = args[0]
  if (!name) {
    throw new UsageError('缺少任务名', '用法：node scripts/task.mjs remove <name>')
  }
  const registry = readRegistry(ctx.root)
  const entry = getEntry(registry, name)

  // 顺序不能反：先停服务（否则端口还被占、文件还被锁），再删 worktree，最后释放登记。
  console.log(`移除任务 "${name}"`)
  await stopEntry(entry)
  writeRegistry(ctx.root, registry)

  if (existsSync(entry.worktree)) {
    const forceArgs = options.force ? ['--force'] : []
    let result = git(ctx.root, ['worktree', 'remove', ...forceArgs, entry.worktree])
    if (result.status !== 0) {
      // 未提交改动会让 remove 失败；再强拆一次，仍失败才报错（不许留半成品却假装成功）。
      result = git(ctx.root, ['worktree', 'remove', '--force', entry.worktree])
    }
    if (result.status !== 0) {
      throw new TaskError(
        `删除 worktree 失败：${(result.stderr || result.stdout || '').trim()}`,
        `手动执行 git worktree remove --force "${entry.worktree}"；若有未提交改动，先在该 worktree 内提交或 git stash`,
      )
    }
    console.log(`  已删除 worktree：${entry.worktree}`)
  } else {
    console.log(`  worktree 目录已不存在，跳过删除：${entry.worktree}`)
  }

  const portText = Object.entries(entry.ports ?? {})
    .map(([portName, port]) => `${portName}=${port}`)
    .join(', ')
  delete registry.tasks[name]
  writeRegistry(ctx.root, registry)
  console.log(`  已删除注册表条目${portText ? `，端口已释放：${portText}` : ''}`)
  console.log(`  分支 ${entry.branch} 保留未删，需要时由人手动合并或删除`)
}

// ---------------------------------------------------------------------------
// 帮助与入口
// ---------------------------------------------------------------------------

function printHelp() {
  console.log(`用法：node scripts/task.mjs <命令> [参数]

AI 并行任务隔离：一个任务 = 一个 git worktree + 一套独占端口 + 一份注册表。

命令：
  add <name>      创建 worktree（分支 task/<name>）+ 分配端口 + 写注册表
  list            列出全部任务（名称 / 分支 / worktree / 端口 / 状态 / pid）
  start <name>    启动该任务的运行态命令，记下 pid
  stop <name>     停止该任务登记的 pid
  remove <name>   停服务 → 删 worktree → 删注册表条目 → 释放端口（顺序不能反）

选项：
  --root <dir>        仓库根目录（注册表与 worktree 都放在这里），默认取脚本所在仓库
  --port <名>=<端口>  追加或覆盖端口名，例：--port http=8686 --port vite=5173
  --port-base <端口>  自动分配端口的基线，默认 8786
  --command <命令>    运行态命令（add 时登记，start 时可临时覆盖）
  --force             remove 时强制删除 worktree
  -h, --help          显示帮助

端口规则：
  端口冲突一律显式失败并以非 0 退出码结束，绝不自动换一个端口。
  自动分配只在「注册表里已被别的任务登记」的端口上递增。

注册表：<仓库根>/${REGISTRY_FILENAME}    worktree：<仓库根>/${WORKTREE_DIRNAME}/<name>`)
}

async function main() {
  let parsed
  try {
    parsed = parseArgs(process.argv.slice(2))
  } catch (error) {
    return reportError(error)
  }

  const { command, args, options } = parsed

  if (options.help) {
    printHelp()
    return 0
  }
  if (!command) {
    printHelp()
    return 1
  }

  const root = path.resolve(options.root ?? process.env.SPARROW_TASK_ROOT ?? DEFAULT_ROOT)
  const portBaseRaw = options.portBase ?? process.env.SPARROW_TASK_PORT_BASE ?? DEFAULT_PORT_BASE
  const portBase = Number(portBaseRaw)
  if (!Number.isInteger(portBase) || portBase < 1 || portBase > 65535) {
    return reportError(new UsageError(`端口基线不合法：${portBaseRaw}`, '用 --port-base <1~65535 的整数> 指定'))
  }
  const ctx = { root, portBase }

  try {
    switch (command) {
      case 'add':
        await cmdAdd(ctx, args, options)
        break
      case 'list':
        cmdList(ctx)
        break
      case 'start':
        await cmdStart(ctx, args, options)
        break
      case 'stop':
        await cmdStop(ctx, args)
        break
      case 'remove':
        await cmdRemove(ctx, args, options)
        break
      case 'help':
        printHelp()
        break
      default:
        return reportError(
          new UsageError(`未知命令：${command}`, '用 node scripts/task.mjs --help 查看可用命令'),
        )
    }
  } catch (error) {
    return reportError(error)
  }

  return 0
}

function reportError(error) {
  if (error instanceof TaskError) {
    process.stderr.write(`错误：${error.message}\n`)
    if (error.nextStep) {
      process.stderr.write(`下一步：${error.nextStep}\n`)
    }
    process.exitCode = error instanceof UsageError ? 2 : 1
    return process.exitCode
  }
  process.stderr.write(`错误：${error instanceof Error ? error.message : String(error)}\n`)
  process.stderr.write('下一步：这是未预期的内部错误，请把上面的信息连同命令一起反馈\n')
  process.exitCode = 1
  return 1
}

const exitCode = await main()
process.exitCode = exitCode

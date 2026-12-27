/**
 * scripts/task.mjs 的自测
 *
 * 每个用例都在自己的临时 git 仓库里跑：脚本用 --root <临时仓库> 覆盖
 * 注册表与 worktree 根目录，所以测试不会碰主仓库的分支、worktree 和注册表。
 * 测试自己创建的临时目录在用例结束时用 fs.rmSync 清掉（进程内删除，不依赖 shell 删除命令）。
 */

import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import fs from 'node:fs'
import net from 'node:net'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

const SCRIPT_PATH = fileURLToPath(new URL('../task.mjs', import.meta.url))

/** 建一个只有一次空提交的临时 git 仓库，作为隔离沙箱 */
function createSandbox(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'sparrow-task-test-'))
  t.after(() => {
    fs.rmSync(dir, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 })
  })

  const git = (args) =>
    spawnSync('git', args, {
      cwd: dir,
      encoding: 'utf8',
      windowsHide: true,
    })

  const init = git(['init', '--initial-branch=main'])
  assert.equal(init.status, 0, `git init 失败：${init.stderr}`)
  const commit = git([
    '-c',
    'user.email=task-test@example.com',
    '-c',
    'user.name=task-test',
    'commit',
    '--allow-empty',
    '-m',
    'init',
  ])
  assert.equal(commit.status, 0, `git commit 失败：${commit.stderr}`)

  return dir
}

function runScript(root, args, env = {}) {
  return spawnSync(process.execPath, [SCRIPT_PATH, ...args, '--root', root], {
    encoding: 'utf8',
    windowsHide: true,
    env: { ...process.env, ...env },
  })
}

function readRegistry(root) {
  return JSON.parse(fs.readFileSync(path.join(root, '.task-registry.json'), 'utf8'))
}

/** 占住一个端口，返回 { port, close() } */
function occupyPort() {
  return new Promise((resolve, reject) => {
    const server = net.createServer()
    server.once('error', reject)
    server.listen({ port: 0, host: '127.0.0.1' }, () => {
      const { port } = server.address()
      resolve({
        port,
        close: () => new Promise((done) => server.close(() => done())),
      })
    })
  })
}

function isAlive(pid) {
  try {
    process.kill(pid, 0)
    return true
  } catch (error) {
    return error.code === 'EPERM'
  }
}

async function waitForFile(file, timeoutMs = 5000) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    if (fs.existsSync(file)) {
      return fs.readFileSync(file, 'utf8')
    }
    await new Promise((resolve) => setTimeout(resolve, 100))
  }
  return null
}

// ---------------------------------------------------------------------------

test('add：注册表写入条目、worktree 目录存在、分配到基线端口', (t) => {
  const root = createSandbox(t)

  const result = runScript(root, ['add', 'demo'])
  assert.equal(result.status, 0, `add 应当成功：${result.stderr}`)

  const registry = readRegistry(root)
  const entry = registry.tasks.demo
  assert.ok(entry, '注册表里应当有 demo 条目')
  assert.equal(entry.branch, 'task/demo')
  assert.equal(entry.state, 'created')
  assert.equal(entry.ports.http, 8786)
  assert.ok(fs.existsSync(entry.worktree), 'worktree 目录应当存在')
  assert.ok(result.stdout.includes('task/demo'), '输出里应当包含分支名')
  assert.ok(result.stdout.includes(String(entry.worktree)), '输出里应当包含 worktree 路径')
})

test('add：同名任务重复创建必须失败退出', (t) => {
  const root = createSandbox(t)

  const first = runScript(root, ['add', 'demo'])
  assert.equal(first.status, 0, `首次 add 应当成功：${first.stderr}`)

  const second = runScript(root, ['add', 'demo'])
  assert.notEqual(second.status, 0, '重复 add 必须以非 0 退出码失败')
  assert.match(second.stderr, /已存在/)
  assert.equal(second.stdout, '', '失败时不应有正常输出')
})

test('端口冲突：显式指定被占用的端口必须显式失败，不静默换端口', async (t) => {
  const root = createSandbox(t)
  const busy = await occupyPort()
  t.after(() => busy.close())

  const result = runScript(root, ['add', 'demo', '--port', `http=${busy.port}`])
  assert.notEqual(result.status, 0, '端口冲突必须以非 0 退出码失败')
  assert.match(result.stderr, new RegExp(`端口 ${busy.port}`))
  assert.match(result.stderr, /被占用/)
  assert.ok(!fs.existsSync(path.join(root, '.task-registry.json')), '失败时不应写入注册表')
  assert.ok(
    !fs.existsSync(path.join(root, '.worktrees', 'demo')),
    '端口冲突时不应留下半成品 worktree',
  )
})

test('端口冲突：自动分配撞上被占用的基线端口时同样显式失败', async (t) => {
  const root = createSandbox(t)
  const busy = await occupyPort()
  t.after(() => busy.close())

  const result = runScript(root, ['add', 'demo'], {
    SPARROW_TASK_PORT_BASE: String(busy.port),
  })
  assert.notEqual(result.status, 0, '基线端口被占用时必须以非 0 退出码失败')
  assert.match(result.stderr, /被占用/)
  assert.ok(!fs.existsSync(path.join(root, '.task-registry.json')))
})

test('端口冲突：两个任务登记同一个端口时第二个必须失败', (t) => {
  const root = createSandbox(t)

  const first = runScript(root, ['add', 'a', '--port', 'http=9100'])
  assert.equal(first.status, 0, `首次 add 应当成功：${first.stderr}`)

  const second = runScript(root, ['add', 'b', '--port', 'http=9100'])
  assert.notEqual(second.status, 0, '端口已被别的任务登记时必须以非 0 退出码失败')
  assert.match(second.stderr, /9100/)
  assert.match(second.stderr, /登记占用/)
  assert.equal(readRegistry(root).tasks.b, undefined, '失败时不应写入注册表条目')
})

test('list：打印出任务名称、分支、端口与状态；空表给出提示而不崩', (t) => {
  const root = createSandbox(t)

  const empty = runScript(root, ['list'])
  assert.equal(empty.status, 0, '空注册表的 list 应当成功退出')
  assert.match(empty.stdout, /没有登记的任务/)

  const added = runScript(root, ['add', 'demo'])
  assert.equal(added.status, 0, `add 应当成功：${added.stderr}`)

  const listed = runScript(root, ['list'])
  assert.equal(listed.status, 0)
  assert.match(listed.stdout, /demo/)
  assert.match(listed.stdout, /task\/demo/)
  assert.match(listed.stdout, /http=8786/)
})

test('start / stop：未配置命令时报错；配置后记录 pid 并能停掉', async (t) => {
  const root = createSandbox(t)

  const noCommandTask = runScript(root, ['add', 'nocmd'])
  assert.equal(noCommandTask.status, 0, `add 应当成功：${noCommandTask.stderr}`)

  const noCommand = runScript(root, ['start', 'nocmd'])
  assert.notEqual(noCommand.status, 0, '未配置运行态命令必须以非 0 退出码失败')
  assert.match(noCommand.stderr, /未配置运行态命令/)

  // 命令在沙箱里写自己的 pid，便于验证整棵进程树被停掉。
  const pidFile = path.join(root, 'sleeper.pid')
  const sleeper = path.join(root, 'sleeper.mjs')
  fs.writeFileSync(
    sleeper,
    [
      "import { writeFileSync } from 'node:fs'",
      'writeFileSync(process.argv[2], String(process.pid))',
      'setInterval(() => {}, 1000)',
      '',
    ].join('\n'),
    'utf8',
  )

  const added = runScript(root, ['add', 'demo', '--command', `node "${sleeper}" "${pidFile}"`])
  assert.equal(added.status, 0, `add 应当成功：${added.stderr}`)
  const started = runScript(root, ['start', 'demo'])
  assert.equal(started.status, 0, `start 应当成功：${started.stderr}`)

  const running = readRegistry(root).tasks.demo
  assert.equal(running.state, 'running')
  assert.ok(running.pid > 0, '应当记录 pid')

  const childPidText = await waitForFile(pidFile)
  assert.ok(childPidText, '子进程应当写出自己的 pid')
  const childPid = Number(childPidText)

  const stopped = runScript(root, ['stop', 'demo'])
  assert.equal(stopped.status, 0, `stop 应当成功：${stopped.stderr}`)

  const stoppedEntry = readRegistry(root).tasks.demo
  assert.equal(stoppedEntry.state, 'stopped')
  assert.equal(stoppedEntry.pid, null)
  assert.ok(!isAlive(childPid), '子进程应当已被一并终止（不能留下占端口的孤儿进程）')
})

test('remove：worktree 与注册表条目都清干净', (t) => {
  const root = createSandbox(t)

  const added = runScript(root, ['add', 'demo'])
  assert.equal(added.status, 0, `add 应当成功：${added.stderr}`)
  const entry = readRegistry(root).tasks.demo
  assert.ok(fs.existsSync(entry.worktree))

  const removed = runScript(root, ['remove', 'demo'])
  assert.equal(removed.status, 0, `remove 应当成功：${removed.stderr}`)

  assert.ok(!fs.existsSync(entry.worktree), 'worktree 目录应当被删除')
  assert.equal(readRegistry(root).tasks.demo, undefined, '注册表条目应当被删除')

  const worktrees = spawnSync('git', ['worktree', 'list'], { cwd: root, encoding: 'utf8' })
  assert.ok(!worktrees.stdout.includes('demo'), 'git worktree list 应当不再包含该任务')
})

test('--help 可用且退出码为 0', (t) => {
  const root = createSandbox(t)
  const result = runScript(root, ['--help'])
  assert.equal(result.status, 0)
  assert.match(result.stdout, /add <name>/)
  assert.match(result.stdout, /remove <name>/)
})

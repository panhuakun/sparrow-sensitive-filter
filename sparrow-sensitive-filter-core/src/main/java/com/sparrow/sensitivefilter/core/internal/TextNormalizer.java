package com.sparrow.sensitivefilter.core.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 归一化的<b>唯一实现</b>：文本侧与词库侧都必须调用这里。
 *
 * <p>两侧各写一份归一化函数必然漂移，症状是"配好的词不命中"，而且改一处只影响一条路径，
 * 排障时几乎不可能从现象反推出原因。因此本类只此一份，其它入口一律转发。
 *
 * <p>分两级：
 * <ul>
 *   <li><b>L1 等长</b>：字段名/键名比较用。全角→半角、小写化、去分隔符，长度不变。</li>
 *   <li><b>L2 变长</b>：值内容判定用。会删除不可见格式字符，必须带位置映射表回映原文。</li>
 * </ul>
 *
 * <p>v1 <b>不做繁简转换</b>：完整繁简映射需要词典级数据，内核不引入这类依赖；
 * 词库侧把简体与繁体写法各写一条即可覆盖，转换规则统一与否的问题也就不存在。
 */
public final class TextNormalizer {

    private TextNormalizer() {
    }

    /** 字段名分隔符：规范化时删除。注意这里必须是真正的转义字符 —— 写成 "\\r" 会把字母 r 也删掉。 */
    private static final String FIELD_SEPARATORS = "_-. \t\n\r";

    /**
     * 不可见字符的正则字符类，供需要用正则收字符的规则引用。
     *
     * <p>与 {@link #isInvisible(char)} 是同一份定义：规则侧再抄一份字符类，改一侧漏改另一侧，
     * 症状是"键名进了归一化才对得上，但正则压根没匹配上"。
     */
    public static final String INVISIBLE_CLASS = "\\p{Cf}\\uFE00-\\uFE0F\\u034F";

    /**
     * 空格类字符的正则字符类（{@code Zs} / {@code Zl} / {@code Zp}）。
     *
     * <p>同样与 {@link #isSpaceLike(char)} 是同一份定义。<b>用它拼"键名字符类"时必须再与
     * {@code [^\u0020]} 求交</b>：{@code Z} 类含 ASCII 空格，而空格在键名里是分隔符 ——
     * 不排除的话回扫键起点会把前一个值和空格一起吞进键名，后面所有键都被跳过。
     *
     * <p>用 {@code p{Z}} 而不是并写 {@code p{Zs}p{Zl}p{Zp}}：两者覆盖同一组字符，
     * 但后者在热路径上每字符要做三次 Unicode 属性查找，实测吞吐低约 8%。
     */
    public static final String SPACE_LIKE_CLASS = "\\p{Z}";

    /**
     * 判断字符是否属于"不可见字符"。
     *
     * <p>按 Unicode 类别判定（{@link Character#FORMAT}），<b>不维护码点白名单</b>：
     * 早期版本只列了 5 个零宽码点，于是软连字符（U+00AD）、LRM（U+200E）、
     * {@code pass\uFE0Fword} 里的变体选择符各自都能让整条规则失效 —— 白名单永远比实际可选字符少一个。
     *
     * <p>变体选择符例外：它属于 {@code Mn}（非间距标记）而不是 {@code Cf}，但对文本语义没有贡献，
     * 只影响字形选择，所以单独收进来。<b>不收全部 {@code Mn}</b> —— 泰文、印地文的标记参与拼写，
     * 按类别一刀切会把那些语言的文本切碎。
     *
     * @param c 字符
     * @return 是否为不可见字符
     */
    public static boolean isInvisible(char c) {
        if (Character.getType(c) == Character.FORMAT) {
            return true;
        }
        return (c >= '\uFE00' && c <= '\uFE0F') || c == '\u034F';
    }

    /**
     * 判断字符是否"与空格肉眼无异"。
     *
     * <p>按 Unicode 类别判定（{@code Zs} / {@code Zl} / {@code Zp}），<b>不维护码点白名单</b>：
     * 早期只收 {@code U+00A0} 与 {@code U+3000}，于是 {@code pass\u2000word}、{@code pass\u2028word}
     * 各自都能让整条键名匹配失效 —— 与"不可见字符不能靠码点白名单拦"是同一个坑。
     *
     * @param c 字符
     * @return 是否为空格类字符
     */
    public static boolean isSpaceLike(char c) {
        // ASCII 空格与控制字符不算：它们本来就是分隔符/正则空白，混进来会让"键名回扫"吞掉空格。
        if (c <= 0x20) {
            return false;
        }
        int type = Character.getType(c);
        return type == Character.SPACE_SEPARATOR
                || type == Character.LINE_SEPARATOR
                || type == Character.PARAGRAPH_SEPARATOR;
    }

    /**
     * 判断字符是否在规范化时应当被丢弃：不可见格式字符、字段名分隔符，以及会折叠成空格的空白。
     *
     * <p>先 {@link #fold(char) fold} 再判定：全角空格与不换行空格（U+00A0）折叠后才是半角空格，
     * 不先折叠就会漏掉它们，症状是"用全角空格分隔的键名不命中"。
     *
     * @param c 字符
     * @return 是否丢弃
     */
    private static boolean isSkippable(char c) {
        char folded = fold(c);
        return isInvisible(folded) || FIELD_SEPARATORS.indexOf(folded) >= 0;
    }

    /**
     * 字段名规范化：去分隔符、去不可见字符、全角转半角、小写。
     *
     * <p>词库侧与文本侧用<b>同一个函数</b>处理，是"配好的词能命中"的前提。
     *
     * @param raw 原始字段名
     * @return 规范化后的字段名
     */
    public static String normalizeFieldName(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (isSkippable(c)) {
                continue;
            }
            sb.append(Character.toLowerCase(fold(c)));
        }
        return sb.toString();
    }

    /**
     * 键名切词：按分隔符、驼峰边界与<b>中英文交界</b>切分。
     *
     * <p>用于区分"密码在末尾"与"密码只是前缀"：
     * {@code user_password} 的末位词是 password（命中），
     * 而 {@code passwordHash} 的末位词是 hash（不命中）——
     * 哈希不是密码，按前缀匹配会把它们一锅端。
     *
     * <p><b>中英文交界也是词边界</b>：{@code 日志password=xxx} 若不切，
     * 整个"日志password"会被当成一个键名，末位词就不是 password，敏感字段名直接漏判 ——
     * 而"日志里直接写 password="恰恰是最常见的形态之一。
     *
     * @param key 原始键名
     * @return 切分后的词（已转小写）
     */
    public static List<String> tokenize(String key) {
        List<String> tokens = new ArrayList<>();
        if (key == null || key.isEmpty()) {
            return tokens;
        }
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (isSkippable(c)) {
                flush(tokens, current);
                continue;
            }
            if (current.length() > 0
                    && (isCamelBoundary(key, i) || isScriptBoundary(current.charAt(current.length() - 1), c))) {
                flush(tokens, current);
            }
            current.append(c);
        }
        flush(tokens, current);
        return tokens;
    }

    /**
     * 值内容规范化（变长）：删除零宽字符、全角转半角、全角空格转半角空格。
     *
     * <p>不改变大小写：大小写不敏感交给正则的 {@code CASE_INSENSITIVE}，
     * 避免逐字符小写化在个别字符上改变长度。
     *
     * @param raw 原始值
     * @return 归一化文本 + 位置映射
     */
    public static NormalizedText normalizeValue(String raw) {
        if (raw == null) {
            return NormalizedText.identity("");
        }
        boolean invisible = false;
        boolean foldable = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (isInvisible(c)) {
                invisible = true;
            } else if (needsFold(c)) {
                foldable = true;
            }
            if (invisible && foldable) {
                break;
            }
        }
        // 绝大多数日志行既没有不可见字符、也没有全角字符：恒等映射，不建位置表。
        // 早期每行都分配 StringBuilder + 两份 int[]，而邻近规则是逐行调用的。
        if (!invisible) {
            return foldable ? NormalizedText.identity(fold(raw)) : NormalizedText.identity(raw);
        }
        StringBuilder sb = new StringBuilder(raw.length());
        int[] offsets = new int[raw.length()];
        int count = 0;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (isInvisible(c)) {
                continue;
            }
            sb.append(fold(c));
            offsets[count++] = i;
        }
        int[] exact = new int[count];
        System.arraycopy(offsets, 0, exact, 0, count);
        return NormalizedText.of(sb.toString(), exact);
    }

    private static String fold(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            sb.append(fold(raw.charAt(i)));
        }
        return sb.toString();
    }

    private static boolean needsFold(char c) {
        return (c >= '\uFF01' && c <= '\uFF5E') || isSpaceLike(c);
    }

    /**
     * 比较用的规范化：去零宽 + 全角转半角 + 小写。
     *
     * <p>用于提示词、豁免值这类<b>只比较、不定位</b>的场景 —— 比较不需要位置映射。
     *
     * @param raw 原始文本
     * @return 规范化后的文本
     */
    public static String normalizeForCompare(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (isInvisible(c)) {
                continue;
            }
            char folded = fold(c);
            sb.append(Character.toLowerCase(folded));
        }
        return sb.toString();
    }

    /**
     * 折叠单个字符：全角 ASCII → 半角，全角空格 / 不换行空格 → 半角空格。
     *
     * <p>刻意保持 1:1 —— 任何会改变长度的折叠都会让位置映射复杂化，
     * 收益却只体现在个别字符上。
     *
     * <p>不换行空格（U+00A0）与全角空格（U+3000）必须一起折叠：它们肉眼与空格无异，
     * 却既不算 {@code \s} 也不在分隔符表里，是"看着一模一样但不命中"的典型来源。
     *
     * @param c 原字符
     * @return 折叠后的字符
     */
    private static char fold(char c) {
        if (c >= '\uFF01' && c <= '\uFF5E') {
            return (char) (c - 0xFEE0);
        }
        if (isSpaceLike(c)) {
            return ' ';
        }
        return c;
    }

    private static void flush(List<String> tokens, StringBuilder current) {
        if (current.length() > 0) {
            tokens.add(current.toString().toLowerCase(Locale.ROOT));
            current.setLength(0);
        }
    }

    /**
     * 判断位置 i 是否是驼峰边界：{@code userPassword} 在 P 处断开，{@code APIKey} 在 K 处断开。
     *
     * @param key 原始键名
     * @param i   当前下标
     * @return 是否为边界
     */
    private static boolean isCamelBoundary(String key, int i) {
        char c = key.charAt(i);
        if (!Character.isUpperCase(c)) {
            return false;
        }
        char prev = key.charAt(i - 1);
        if (Character.isLowerCase(prev) || Character.isDigit(prev)) {
            return true;
        }
        return Character.isUpperCase(prev) && i + 1 < key.length() && Character.isLowerCase(key.charAt(i + 1));
    }

    /**
     * 中英文交界判定：汉字与拉丁字母相邻时算词边界。
     *
     * <p>只处理"汉字 ↔ 拉丁字母"，不动数字边界（{@code abc123} 不该被切开）。
     *
     * @param prev 前一个字符
     * @param cur  当前字符
     * @return 是否为边界
     */
    private static boolean isScriptBoundary(char prev, char cur) {
        if (!Character.isLetter(prev) || !Character.isLetter(cur)) {
            return false;
        }
        return isHan(prev) != isHan(cur);
    }

    private static boolean isHan(char c) {
        return Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN;
    }
}

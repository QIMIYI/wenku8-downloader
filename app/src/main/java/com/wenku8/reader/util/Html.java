package com.wenku8.reader.util;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * HTML 解析小工具，够用就好：不引入 jsoup，减少 APK 体积与依赖风险。
 */
public final class Html {

    private static final Pattern SCRIPT =
            Pattern.compile("<script[^>]*>.*?</script>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern STYLE =
            Pattern.compile("<style[^>]*>.*?</style>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);
    private static final Pattern TAG = Pattern.compile("<[^>]+>");
    private static final Pattern MULTI_NL = Pattern.compile("\n{3,}");

    private Html() {
    }

    public static String unescape(String s) {
        if (s == null) return "";
        if (s.indexOf('&') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c != '&') {
                sb.append(c);
                i++;
                continue;
            }
            int semi = s.indexOf(';', i + 1);
            if (semi < 0 || semi - i > 12) {
                sb.append(c);
                i++;
                continue;
            }
            String ent = s.substring(i + 1, semi);
            String rep = null;
            if (ent.equals("nbsp")) rep = " ";
            else if (ent.equals("amp")) rep = "&";
            else if (ent.equals("lt")) rep = "<";
            else if (ent.equals("gt")) rep = ">";
            else if (ent.equals("quot")) rep = "\"";
            else if (ent.equals("apos")) rep = "'";
            else if (ent.equals("#39")) rep = "'";
            else if (ent.startsWith("#x") || ent.startsWith("#X")) {
                try {
                    rep = new String(Character.toChars(Integer.parseInt(ent.substring(2), 16)));
                } catch (Exception ignored) {
                }
            } else if (ent.startsWith("#")) {
                try {
                    rep = new String(Character.toChars(Integer.parseInt(ent.substring(1))));
                } catch (Exception ignored) {
                }
            }
            if (rep != null) {
                sb.append(rep);
                i = semi + 1;
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    /** 去掉所有标签，<br> 与块级结束标签转成换行（保留段落结构） */
    public static String strip(String html) {
        if (html == null) return "";
        String s = SCRIPT.matcher(html).replaceAll(" ");
        s = STYLE.matcher(s).replaceAll(" ");
        s = COMMENT.matcher(s).replaceAll(" ");
        s = Pattern.compile("<br\\s*/?>", Pattern.CASE_INSENSITIVE).matcher(s).replaceAll("\n");
        s = Pattern.compile("</(p|div|tr|li|h[1-6]|dd|dt)>", Pattern.CASE_INSENSITIVE).matcher(s).replaceAll("\n");
        s = Pattern.compile("<(p|div|tr|li|h[1-6]|dd|dt)[^>]*>", Pattern.CASE_INSENSITIVE).matcher(s).replaceAll("\n");
        s = TAG.matcher(s).replaceAll("");
        s = unescape(s);
        s = s.replace('\u00a0', ' ').replace("\r", "");
        s = s.replaceAll("[ \\t]+", " ");
        s = s.replaceAll("\\n[ \\t]+", "\n");
        s = s.replaceAll("^\\s+|\\s+$", "");
        return s;
    }

    /** 单行文本：压缩所有空白，适合标题、作者这类字段 */
    public static String stripLine(String html) {
        return clean(strip(html));
    }

    /** 单行化：压缩空白、去首尾 */
    public static String clean(String s) {
        if (s == null) return "";
        s = s.replace('\u3000', ' ').replace('\u00a0', ' ');
        s = s.replaceAll("[ \\t]+", " ").replaceAll("\\n[ \\t]*", "\n");
        s = s.replaceAll("\\n{2,}", "\n").trim();
        return s;
    }

    /** 正文清理：保留段落结构 */
    public static String cleanBody(String s) {
        if (s == null) return "";
        s = s.replace('\u3000', ' ').replace('\u00a0', ' ');
        s = s.replaceAll("[ \\t]+\\n", "\n");
        s = s.replaceAll("\\n[ \\t]+", "\n");
        s = MULTI_NL.matcher(s).replaceAll("\n\n");
        return s.trim();
    }

    public static String pick(String html, String regex, int group) {
        if (html == null) return null;
        Matcher m = Pattern.compile(regex, Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(html);
        if (m.find()) {
            return m.group(group);
        }
        return null;
    }

    public static List<String> all(String html, String regex, int group) {
        List<String> list = new ArrayList<>();
        if (html == null) return list;
        Matcher m = Pattern.compile(regex, Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(html);
        while (m.find()) {
            list.add(m.group(group));
        }
        return list;
    }

    public static String abs(String base, String href) {
        if (href == null) return "";
        href = href.trim();
        if (href.startsWith("http://") || href.startsWith("https://")) return href;
        if (href.startsWith("//")) return "https:" + href;
        if (href.startsWith("/")) {
            String b = base;
            int idx = b.indexOf("://");
            if (idx > 0) {
                int slash = b.indexOf('/', idx + 3);
                if (slash > 0) b = b.substring(0, slash);
            }
            return b + href;
        }
        // 相对链接：相对当前页面所在目录
        String b = base;
        int qm = b.indexOf('?');
        if (qm > 0) b = b.substring(0, qm);
        int hash = b.indexOf('#');
        if (hash > 0) b = b.substring(0, hash);
        if (!b.endsWith("/")) {
            int slash = b.lastIndexOf('/');
            if (slash > 0) b = b.substring(0, slash + 1);
        }
        return normalizeDots(b + href);
    }

    /** 规范化链接里的 ./ 与 ../ */
    private static String normalizeDots(String url) {
        if (url == null || (!url.contains("/../") && !url.contains("/./"))) return url;
        int idx = url.indexOf("://");
        if (idx < 0) return url;
        String prefix = url.substring(0, idx + 3);
        String rest = url.substring(idx + 3);
        String[] parts = rest.split("/", -1);
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            if (p.equals("..")) {
                if (out.size() > 1) out.remove(out.size() - 1);
            } else if (!p.equals(".")) {
                out.add(p);
            }
        }
        StringBuilder sb = new StringBuilder(prefix);
        for (int i = 0; i < out.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(out.get(i));
        }
        return sb.toString();
    }

    /** 取某个 id 的 div 内部文本（不处理嵌套，取到下一个同级 div 之前） */
    public static String divById(String html, String id) {
        if (html == null) return null;
        Matcher m = Pattern.compile(
                "<div[^>]+id=[\"']" + Pattern.quote(id) + "[\"'][^>]*>(.*?)</div>",
                Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(html);
        if (m.find()) return m.group(1);
        return null;
    }

    /**
     * TXT 里去掉插图占位行。正文内部仍保留 [插图] 标记，EPUB 靠它定位图片；
     * 纯文本放不了图，所以导出 TXT 前把整行删掉，不留空行。
     */
    public static String stripIllustrationMarks(String text) {
        if (text == null) return "";
        String s = text.replaceAll("(?m)^[ \\t]*\\[插图\\][ \\t]*\\r?\\n?", "");
        s = s.replaceAll("\\n{3,}", "\n\n");
        return s.trim();
    }

    /** 文件名安全化 */    public static String safeName(String name) {
        if (name == null) name = "";
        name = name.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_").trim();
        name = name.replaceAll("\\.+$", "");
        if (name.length() > 80) name = name.substring(0, 80);
        if (name.length() == 0) name = "未命名";
        return name;
    }
}

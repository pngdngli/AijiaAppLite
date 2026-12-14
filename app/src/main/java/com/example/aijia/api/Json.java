package com.example.aijia.api;

import java.util.Map;

/**
 * 紧凑 JSON 序列化：key 按插入顺序, separators=(',',':')。
 * 对齐 Python json.dumps(obj, separators=(',', ':'), ensure_ascii=...)。
 * 签名要求序列化字节完全一致, 故不依赖 org.json 的字段顺序。
 */
public final class Json {
    private Json() {}

    public static String stringify(Object value) { return stringify(value, false); }

    public static String stringify(Object value, boolean ensureAscii) {
        StringBuilder sb = new StringBuilder();
        write(value, sb, ensureAscii);
        return sb.toString();
    }

    private static void write(Object value, StringBuilder sb, boolean ascii) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof Boolean) {
            sb.append(((Boolean) value) ? "true" : "false");
        } else if (value instanceof Number) {
            sb.append(value.toString());
        } else if (value instanceof String) {
            quote((String) value, sb, ascii);
        } else if (value instanceof Map) {
            sb.append('{');
            boolean first = true;
            for (Object o : ((Map<?, ?>) value).entrySet()) {
                Map.Entry<?, ?> e = (Map.Entry<?, ?>) o;
                if (!first) sb.append(',');
                first = false;
                quote(String.valueOf(e.getKey()), sb, ascii);
                sb.append(':');
                write(e.getValue(), sb, ascii);
            }
            sb.append('}');
        } else if (value instanceof Iterable) {
            sb.append('[');
            boolean first = true;
            for (Object item : (Iterable<?>) value) {
                if (!first) sb.append(',');
                first = false;
                write(item, sb, ascii);
            }
            sb.append(']');
        } else {
            quote(value.toString(), sb, ascii);
        }
    }

    private static void quote(String s, StringBuilder sb, boolean ascii) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20 || (ascii && c > 0x7E)) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }
}

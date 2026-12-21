package com.abrah.nightmare.npu;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Strict JSON reader for private interchange manifests. No Android or third-party dependency. */
final class DirectorBundleJson {
    private final String text;
    private int cursor;
    private DirectorBundleJson(String text) { this.text = text; }

    static Object parse(String input) throws IOException {
        DirectorBundleJson p = new DirectorBundleJson(input);
        Object value = p.value(0);
        p.space();
        if (p.cursor != input.length()) throw p.error("Trailing JSON");
        return value;
    }
    private IOException error(String message) { return new IOException(message + " at JSON offset " + cursor); }
    private void space() {
        while (cursor < text.length()) {
            char c = text.charAt(cursor);
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t') cursor++; else break;
        }
    }
    private boolean eat(char c) {
        space();
        if (cursor < text.length() && text.charAt(cursor) == c) { cursor++; return true; }
        return false;
    }
    private void need(char c) throws IOException { if (!eat(c)) throw error("Expected " + c); }
    private Object value(int depth) throws IOException {
        if (depth > 80) throw error("JSON nesting limit");
        space();
        if (cursor >= text.length()) throw error("Missing JSON value");
        char c = text.charAt(cursor);
        switch (c) {
            case '{': {
                cursor++;
                Map<String,Object> map = new LinkedHashMap<>();
                if (eat('}')) return map;
                do {
                    String key = string();
                    if (map.containsKey(key)) throw error("Duplicate JSON key");
                    need(':');
                    map.put(key,value(depth+1));
                } while (eat(','));
                need('}');
                return map;
            }
            case '[': {
                cursor++;
                List<Object> list = new ArrayList<>();
                if (eat(']')) return list;
                do { list.add(value(depth+1)); } while (eat(','));
                need(']');
                return list;
            }
            case '"': return string();
            case 't': literal("true"); return Boolean.TRUE;
            case 'f': literal("false"); return Boolean.FALSE;
            case 'n': literal("null"); return null;
            default: return number();
        }
    }
    private void literal(String value) throws IOException {
        if (!text.startsWith(value,cursor)) throw error("Invalid JSON literal");
        cursor += value.length();
    }
    private String string() throws IOException {
        space();
        if (cursor>=text.length() || text.charAt(cursor++)!='"') throw error("Expected JSON string");
        StringBuilder b=new StringBuilder();
        while (cursor<text.length()) {
            char c=text.charAt(cursor++);
            if(c=='"')return b.toString();
            if(c<32)throw error("Control character in string");
            if(c!='\\'){ b.append(c); continue; }
            if(cursor>=text.length())throw error("Broken escape");
            c=text.charAt(cursor++);
            switch(c) {
                case '"':case '\\':case '/':b.append(c);break;
                case 'b':b.append('\b');break;
                case 'f':b.append('\f');break;
                case 'n':b.append('\n');break;
                case 'r':b.append('\r');break;
                case 't':b.append('\t');break;
                case 'u':
                    if(cursor+4>text.length())throw error("Broken Unicode escape");
                    int cp=0;
                    for(int i=0;i<4;i++){int digit=Character.digit(text.charAt(cursor++),16);if(digit<0)throw error("Invalid Unicode escape");cp=(cp<<4)|digit;}
                    b.append((char)cp);break;
                default:throw error("Unknown escape");
            }
        }
        throw error("Unterminated string");
    }
    private Number number() throws IOException {
        int start=cursor;
        if(cursor<text.length()&&text.charAt(cursor)=='-')cursor++;
        if(cursor>=text.length())throw error("Broken number");
        if(text.charAt(cursor)=='0')cursor++;
        else {if(!digit(text.charAt(cursor))||text.charAt(cursor)=='0')throw error("Invalid number");while(cursor<text.length()&&digit(text.charAt(cursor)))cursor++;}
        boolean real=false;
        if(cursor<text.length()&&text.charAt(cursor)=='.'){real=true;cursor++;int first=cursor;while(cursor<text.length()&&digit(text.charAt(cursor)))cursor++;if(first==cursor)throw error("Missing decimal");}
        if(cursor<text.length()&&(text.charAt(cursor)=='e'||text.charAt(cursor)=='E')){
            real=true;cursor++;if(cursor<text.length()&&(text.charAt(cursor)=='+'||text.charAt(cursor)=='-'))cursor++;
            int first=cursor;while(cursor<text.length()&&digit(text.charAt(cursor)))cursor++;if(first==cursor)throw error("Missing exponent");
        }
        String s=text.substring(start,cursor);
        try {
            if(!real)return Long.valueOf(s);
            double n=Double.parseDouble(s);if(Double.isNaN(n)||Double.isInfinite(n))throw error("Non-finite JSON number");
            return n;
        } catch(NumberFormatException ex){throw error("Invalid number");}
    }
    private static boolean digit(char c){return c>='0'&&c<='9';}
}

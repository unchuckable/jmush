package com.github.unchuckable.jmush.http;

import com.github.unchuckable.jmush.clib.CLocale;
import java.util.Map;

/**
 * Just enough JSON for request bodies: one object, whose fields become arguments -- strings as they
 * are, numbers as written, {@code true}/{@code false} as {@code 1}/{@code 0}, {@code null} as
 * empty, nested objects and arrays as their JSON text.
 */
final class Json {

  private final String text;
  private int at;

  private Json(String text) {
    this.text = text;
  }

  /** {@code text}'s fields into {@code args} (names lowercased; the first of a name wins). */
  static void fields(String text, Map<String, String> args) {
    Json json = new Json(text);
    json.space();
    json.expect('{');
    json.space();
    if (json.peek() == '}') {
      json.at++;
    } else {
      while (true) {
        json.space();
        String name = json.string();
        json.space();
        json.expect(':');
        json.space();
        args.putIfAbsent(CLocale.toLower(name), json.value());
        json.space();
        char c = json.next();
        if (c == '}') {
          break;
        }
        if (c != ',') {
          throw json.error("expected , or }");
        }
      }
    }
    json.space();
    if (json.at != text.length()) {
      throw json.error("text after the object");
    }
  }

  private String value() {
    char c = peek();
    switch (c) {
      case '"':
        return string();
      case '{', '[':
        int start = at;
        skipNested();
        return text.substring(start, at);
      case 't':
        literal("true");
        return "1";
      case 'f':
        literal("false");
        return "0";
      case 'n':
        literal("null");
        return "";
      default:
        int from = at;
        while (at < text.length() && "+-0123456789.eE".indexOf(text.charAt(at)) >= 0) {
          at++;
        }
        if (from == at) {
          throw error("expected a value");
        }
        return text.substring(from, at);
    }
  }

  private String string() {
    expect('"');
    StringBuilder out = new StringBuilder();
    while (true) {
      char c = next();
      if (c == '"') {
        return out.toString();
      }
      if (c < 0x20) {
        throw error("control character in a string");
      }
      if (c != '\\') {
        out.append(c);
        continue;
      }
      char e = next();
      switch (e) {
        case '"', '\\', '/' -> out.append(e);
        case 'b' -> out.append('\b');
        case 'f' -> out.append('\f');
        case 'n' -> out.append('\n');
        case 'r' -> out.append('\r');
        case 't' -> out.append('\t');
        case 'u' -> {
          if (at + 4 > text.length()) {
            throw error("short \\u escape");
          }
          try {
            out.append((char) Integer.parseInt(text.substring(at, at + 4), 16));
          } catch (NumberFormatException ex) {
            throw error("bad \\u escape");
          }
          at += 4;
        }
        default -> throw error("bad escape");
      }
    }
  }

  /** Past a nested object or array (strings inside skipped as strings). */
  private void skipNested() {
    int depth = 0;
    do {
      char c = peek();
      if (c == '"') {
        string();
        continue;
      }
      at++;
      if (c == '{' || c == '[') {
        depth++;
      } else if (c == '}' || c == ']') {
        depth--;
      }
    } while (depth > 0);
  }

  private void literal(String word) {
    if (!text.startsWith(word, at)) {
      throw error("expected " + word);
    }
    at += word.length();
  }

  private void space() {
    while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) {
      at++;
    }
  }

  private char peek() {
    if (at >= text.length()) {
      throw error("unexpected end");
    }
    return text.charAt(at);
  }

  private char next() {
    char c = peek();
    at++;
    return c;
  }

  private void expect(char c) {
    if (next() != c) {
      throw error("expected " + c);
    }
  }

  private IllegalArgumentException error(String message) {
    return new IllegalArgumentException("JSON at " + at + ": " + message);
  }
}

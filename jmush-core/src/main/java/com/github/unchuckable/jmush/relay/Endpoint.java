package com.github.unchuckable.jmush.relay;

/** A host name or address and a port, written {@code host:port} ({@code [::1]:6271} for IPv6). */
public record Endpoint(String host, int port) {

  /** Reads {@code text}; a port alone is on {@code 127.0.0.1}. */
  public static Endpoint parse(String text) {
    int colon = text.lastIndexOf(':');
    String host = colon < 0 ? "127.0.0.1" : text.substring(0, colon);
    if (host.startsWith("[") && host.endsWith("]")) {
      host = host.substring(1, host.length() - 1);
    } else if (host.indexOf(':') >= 0) {
      host = ""; // an IPv6 address needs its brackets: "::1" isn't host "::", port 1
    }
    try {
      int port = Integer.parseInt(text.substring(colon + 1));
      if (!host.isEmpty() && port >= 0 && port <= 65535) {
        return new Endpoint(host, port);
      }
    } catch (NumberFormatException e) {
      // reported below
    }
    throw new IllegalArgumentException("not an address and port: " + text);
  }

  @Override
  public String toString() {
    return (host.indexOf(':') >= 0 ? "[" + host + "]" : host) + ":" + port;
  }
}

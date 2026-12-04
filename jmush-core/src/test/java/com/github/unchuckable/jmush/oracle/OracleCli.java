package com.github.unchuckable.jmush.oracle;

/**
 * Interactive probe: evaluates one or more mushcode snippets against a running oracle server over a
 * single connection/session and prints each result. Connection details come from {@link
 * OracleClient}'s environment variables, so the common case (a local dev-built netmush on the
 * default port) needs no arguments.
 *
 * <p>Each CLI argument is its own snippet (quote each one separately); {@code -c <command>} sends a
 * raw command instead (e.g. {@code -c '@dig Room'}) and prints its reply. Batching them into one
 * session avoids paying for a fresh TCP connect + login handshake per probe, which matters when
 * probing many small cases in a row.
 */
public final class OracleCli {

  private OracleCli() {}

  public static void main(String[] args) throws Exception {
    if (args.length == 0) {
      System.err.println("usage: oracle [-c <command>|<mushcode snippet>] ...");
      System.exit(2);
    }

    try (OracleClient client = new OracleClient()) {
      client.login();
      for (int i = 0; i < args.length; i++) {
        boolean raw = args[i].equals("-c") && i + 1 < args.length;
        String snippet = raw ? args[++i] : args[i];
        if (args.length > 1) {
          System.out.println("=== " + (raw ? "-c " : "") + snippet + " ===");
        }
        System.out.println(raw ? client.command(snippet) : client.eval(snippet));
      }
      client.quit();
    }
  }
}

// Requests the helper understands. One line per request:
//   <secret> status
//   <secret> lights-reset
// Anything else is refused. Fan control was removed 2026-12-16; the only mutating action
// is lights-reset (fixed USB VID/PID whitelist, no caller arguments).
using System;

namespace KynthosFanHelper
{
    public enum CommandKind { Status, LightsReset, Refused }

    public sealed class Command
    {
        public CommandKind Kind;
        public string Why;
    }

    public static class Protocol
    {
        public const int MaxLineLength = 256;

        public static Command Parse(string line, string secret)
        {
            if (line == null || line.Length > MaxLineLength) return Refuse("bad request");
            string[] parts = line.Trim().Split(new[] { ' ' }, StringSplitOptions.RemoveEmptyEntries);
            if (parts.Length != 2) return Refuse("bad request");
            if (!SecretsMatch(parts[0], secret)) return Refuse("not allowed");
            if (parts[1] == "status")
                return new Command { Kind = CommandKind.Status };
            if (parts[1] == "lights-reset")
                return new Command { Kind = CommandKind.LightsReset };
            return Refuse("unknown request");
        }

        private static Command Refuse(string why)
        {
            return new Command { Kind = CommandKind.Refused, Why = why };
        }

        /// Compares without stopping at the first difference.
        public static bool SecretsMatch(string given, string expected)
        {
            if (string.IsNullOrEmpty(expected) || expected.Length < 16) return false;
            if (given == null) return false;
            int diff = given.Length ^ expected.Length;
            int n = Math.Min(given.Length, expected.Length);
            for (int i = 0; i < n; i++) diff |= given[i] ^ expected[i];
            return diff == 0;
        }
    }
}

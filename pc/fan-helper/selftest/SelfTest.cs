// Self test for request parsing and the secret check. Build and run: see build.ps1 (-SelfTestOnly).
using System;
using KynthosFanHelper;

public static class SelfTest
{
    private static int _failed;
    private static int _passed;

    private static void Check(bool ok, string name)
    {
        if (ok) { _passed++; return; }
        _failed++;
        Console.WriteLine("FAIL: " + name);
    }

    public static int Main()
    {
        const string secret = "0123456789abcdef0123456789abcdef";

        // Status parsing.
        Check(Protocol.Parse(secret + " status", secret).Kind == CommandKind.Status, "status ok");
        Check(Protocol.Parse("  " + secret + "   status  ", secret).Kind == CommandKind.Status, "trimmed status ok");
        Check(Protocol.Parse(secret + " default", secret).Kind == CommandKind.Refused, "default refused");
        Check(Protocol.Parse(secret + " profile quiet", secret).Kind == CommandKind.Refused, "profile refused");
        Check(Protocol.Parse(secret + " pwm 0 10", secret).Kind == CommandKind.Refused, "pwm refused");
        Check(Protocol.Parse(secret + " status extra", secret).Kind == CommandKind.Refused, "extra word refused");
        Check(Protocol.Parse(new string('a', 400), secret).Kind == CommandKind.Refused, "long line refused");

        // Lights reset parsing.
        Check(Protocol.Parse(secret + " lights-reset", secret).Kind == CommandKind.LightsReset, "lights-reset ok");
        Check(Protocol.Parse("  " + secret + "   lights-reset  ", secret).Kind == CommandKind.LightsReset, "trimmed lights-reset ok");
        Check(Protocol.Parse(secret + " lights-reset USB\\VID_048D", secret).Kind == CommandKind.Refused, "lights-reset with id refused");
        Check(Protocol.Parse(secret + " lights-reset extra", secret).Kind == CommandKind.Refused, "lights-reset extra word refused");
        Check(Protocol.Parse("wrong lights-reset", secret).Kind == CommandKind.Refused, "lights-reset wrong secret refused");
        Check(Protocol.Parse("lights-reset", secret).Kind == CommandKind.Refused, "lights-reset missing secret refused");

        // Secret check.
        Check(Protocol.SecretsMatch(secret, secret), "matching secret accepted");
        Check(!Protocol.SecretsMatch("wrong", secret), "wrong secret rejected");
        Check(!Protocol.SecretsMatch(null, secret), "null secret rejected");
        Check(!Protocol.SecretsMatch("", ""), "empty expected secret rejected");
        Check(!Protocol.SecretsMatch("short", "short"), "short secret rejected");
        Check(Protocol.Parse("wrong status", secret).Kind == CommandKind.Refused, "wrong secret refused");
        Check(Protocol.Parse("status", secret).Kind == CommandKind.Refused, "missing secret refused");
        Check(Protocol.Parse("", secret).Kind == CommandKind.Refused, "empty refused");
        Check(Protocol.Parse(null, secret).Kind == CommandKind.Refused, "null refused");
        Check(Protocol.Parse(" status", "").Kind == CommandKind.Refused, "empty secret never matches");
        Check(Protocol.Parse("short status", "short").Kind == CommandKind.Refused, "short secret never matches");

        Console.WriteLine("self test: " + _passed + " passed, " + _failed + " failed");
        return _failed == 0 ? 0 : 1;
    }
}

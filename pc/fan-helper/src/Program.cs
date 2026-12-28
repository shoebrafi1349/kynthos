// Kynthos fan helper. Runs elevated (scheduled task "Kynthos fan helper") to read CPU
// temperature sensors and restart the USB lighting chip on request (fan control removed 2026-12-16).
//   KynthosFanHelper.exe --list                         read only: print CPU temperatures
//   KynthosFanHelper.exe --run --secret-file <path>
using System;
using System.IO;
using System.Threading;

namespace KynthosFanHelper
{
    public static class Program
    {
        private const int TickMs = 2000;

        public static int Main(string[] args)
        {
            if (Array.IndexOf(args, "--list") >= 0) return List();
            if (Array.IndexOf(args, "--run") >= 0) return Run(args);
            Console.Error.WriteLine("usage: KynthosFanHelper --list | --run --secret-file <path>");
            return 2;
        }

        private static int List()
        {
            using (var engine = new FanEngine())
            {
                engine.Open();
                Console.Write(engine.Listing());
                Console.WriteLine("CPU temperature: " + engine.CpuCelsius());
            }
            return 0;
        }

        private static string ArgValue(string[] args, string name)
        {
            int i = Array.IndexOf(args, name);
            return i >= 0 && i + 1 < args.Length ? args[i + 1] : null;
        }

        private static int Run(string[] args)
        {
            string secretFile = ArgValue(args, "--secret-file");
            if (secretFile == null || !File.Exists(secretFile)) { Console.Error.WriteLine("no secret file"); return 3; }
            string secret = File.ReadAllText(secretFile).Trim();
            if (secret.Length < 32) { Console.Error.WriteLine("secret too short"); return 3; }

            using (var engine = new FanEngine())
            {
                engine.Open();
                var server = new PipeServer(engine, secret);
                var thread = new Thread(server.Serve) { IsBackground = true, Name = "pipe" };
                thread.Start();
                // A file named fan-helper.stop next to the secret asks the helper to quit
                // (the uninstaller uses it).
                string stopFile = Path.Combine(Path.GetDirectoryName(Path.GetFullPath(secretFile)), "fan-helper.stop");
                while (!File.Exists(stopFile))
                {
                    Thread.Sleep(TickMs);
                }
                try { File.Delete(stopFile); } catch (Exception) { }
                server.Stop();
                return 0;
            }
        }
    }
}

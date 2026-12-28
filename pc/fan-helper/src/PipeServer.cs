// Named pipe the Kynthos app talks to. Only the user who started the helper can open it, and every
// request must carry the per-install secret. Requests go through Protocol.Parse (a whitelist).
using System;
using System.IO;
using System.IO.Pipes;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

namespace KynthosFanHelper
{
    public sealed class PipeServer
    {
        public const string PipeName = "kynthos-fan-helper";
        private const int ReadTimeoutMs = 5000;
        private readonly FanEngine _engine;
        private readonly string _secret;
        private volatile bool _stop;

        public PipeServer(FanEngine engine, string secret)
        {
            _engine = engine;
            _secret = secret;
        }

        public void Stop() { _stop = true; }

        public void Serve()
        {
            while (!_stop)
            {
                NamedPipeServerStream pipe = null;
                try
                {
                    pipe = Create();
                    pipe.WaitForConnection();
                    NamedPipeServerStream accepted = pipe;
                    pipe = null;
                    Task.Run(delegate { ServeClient(accepted); });
                }
                catch (Exception)
                {
                    if (pipe != null)
                    {
                        try { pipe.Dispose(); } catch (Exception) { }
                    }
                    Thread.Sleep(200);
                }
            }
        }

        private void ServeClient(NamedPipeServerStream pipe)
        {
            try
            {
                using (pipe)
                {
                    Handle(pipe);
                }
            }
            catch (Exception)
            {
            }
        }

        private static NamedPipeServerStream Create()
        {
            var security = new PipeSecurity();
            SecurityIdentifier me = WindowsIdentity.GetCurrent().User;
            security.AddAccessRule(new PipeAccessRule(me, PipeAccessRights.ReadWrite, AccessControlType.Allow));
            return new NamedPipeServerStream(PipeName, PipeDirection.InOut, 4, PipeTransmissionMode.Byte,
                PipeOptions.None, 1024, 1024, security);
        }

        private void Handle(NamedPipeServerStream pipe)
        {
            string line = ReadLine(pipe);
            Command cmd = Protocol.Parse(line, _secret);
            string reply;
            if (cmd.Kind == CommandKind.Status)
            {
                reply = _engine.StatusJson();
            }
            else if (cmd.Kind == CommandKind.LightsReset)
            {
                reply = LightsReset.RunJson();
            }
            else
            {
                reply = "{\"ok\":false,\"error\":" + FanEngine.Quote(cmd.Why) + "}";
            }
            byte[] bytes = Encoding.UTF8.GetBytes(reply + "\n");
            pipe.Write(bytes, 0, bytes.Length);
            pipe.Flush();
        }

        /// Reads one line of at most MaxLineLength characters, giving up after a few seconds.
        private static string ReadLine(Stream s)
        {
            Task<string> read = Task.Run(delegate
            {
                var sb = new StringBuilder();
                var one = new byte[1];
                while (sb.Length <= Protocol.MaxLineLength)
                {
                    if (s.Read(one, 0, 1) <= 0) break;
                    if (one[0] == (byte)'\n') break;
                    sb.Append((char)one[0]);
                }
                return sb.ToString();
            });
            return read.Wait(ReadTimeoutMs) ? read.Result : null;
        }
    }
}

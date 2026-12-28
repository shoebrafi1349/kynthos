// Talks to LibreHardwareMonitor (MPL-2.0) for CPU temperature sensor readings.
// Fan control was removed 2026-12-16.
using System;
using System.Globalization;
using System.Text;
using LibreHardwareMonitor.Hardware;

namespace KynthosFanHelper
{
    public sealed class FanEngine : IDisposable
    {
        private readonly object _gate = new object();
        private readonly Computer _computer;
        private bool _opened;

        public FanEngine()
        {
            _computer = new Computer { IsCpuEnabled = true };
        }

        public void Open()
        {
            _computer.Open();
            _opened = true;
        }

        private static void UpdateAll(IHardware hw)
        {
            hw.Update();
            foreach (IHardware sub in hw.SubHardware) UpdateAll(sub);
        }

        /// NaN when the CPU temperature cannot be read.
        public double CpuCelsius()
        {
            double best = double.NaN;
            double any = double.NaN;
            foreach (IHardware hw in _computer.Hardware)
            {
                if (hw.HardwareType != HardwareType.Cpu) continue;
                UpdateAll(hw);
                foreach (ISensor s in hw.Sensors)
                {
                    if (s.SensorType != SensorType.Temperature || !s.Value.HasValue) continue;
                    double v = s.Value.Value;
                    if (v <= 0 || v > 150) continue;
                    if (s.Name.IndexOf("Tctl", StringComparison.OrdinalIgnoreCase) >= 0
                        || s.Name.IndexOf("Package", StringComparison.OrdinalIgnoreCase) >= 0)
                        best = double.IsNaN(best) ? v : Math.Max(best, v);
                    any = double.IsNaN(any) ? v : Math.Max(any, v);
                }
            }
            return double.IsNaN(best) ? any : best;
        }

        /// One JSON line describing what the helper sees. Read only.
        public string StatusJson()
        {
            lock (_gate)
            {
                double cpu = CpuCelsius();
                return "{\"ok\":true,\"cpu_celsius\":"
                    + Num(double.IsNaN(cpu) ? (double?)null : cpu)
                    + "}";
            }
        }

        /// Plain text listing for --list (no writes of any kind).
        public string Listing()
        {
            var sb = new StringBuilder();
            foreach (IHardware hw in _computer.Hardware)
                Describe(hw, sb, 0);
            return sb.ToString();
        }

        private static void Describe(IHardware hw, StringBuilder sb, int depth)
        {
            UpdateAll(hw);
            sb.Append(' ', depth * 2).Append(hw.HardwareType).Append(": ").AppendLine(hw.Name);
            foreach (ISensor s in hw.Sensors)
            {
                if (s.SensorType != SensorType.Temperature) continue;
                sb.Append(' ', depth * 2 + 2).Append(s.SensorType).Append(" | ").Append(s.Name)
                  .Append(" = ").Append(s.Value.HasValue ? s.Value.Value.ToString("0.#", CultureInfo.InvariantCulture) : "n/a")
                  .AppendLine();
            }
            foreach (IHardware sub in hw.SubHardware) Describe(sub, sb, depth + 1);
        }

        private static string Num(double? v)
        {
            if (!v.HasValue || double.IsNaN(v.Value) || double.IsInfinity(v.Value)) return "null";
            return v.Value.ToString("0.#", CultureInfo.InvariantCulture);
        }

        public static string Quote(string s)
        {
            var sb = new StringBuilder("\"");
            foreach (char ch in s ?? "")
            {
                if (ch == '"' || ch == '\\') sb.Append('\\').Append(ch);
                else if (ch < 32) sb.Append(' ');
                else sb.Append(ch);
            }
            return sb.Append('"').ToString();
        }

        public void Dispose()
        {
            lock (_gate)
            {
                if (_opened) { try { _computer.Close(); } catch (Exception) { } }
                _opened = false;
            }
        }
    }
}

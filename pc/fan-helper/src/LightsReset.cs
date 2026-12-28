// Elevated USB lighting chip reset for Gigabyte/ITE RGB controllers.
// Runs under its own lock so status reads are never blocked.
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Runtime.InteropServices;
using Microsoft.Win32;

namespace KynthosFanHelper
{
    public static class LightsReset
    {
        private const int PnputilTimeoutMs = 15000;
        private const double CooldownSeconds = 60.0;
        private const uint CmLocateDevnodeNormal = 0x00000000;
        private const uint CrSuccess = 0x00000000;

        private static readonly string[] TargetUsbKeys = new[]
        {
            "VID_048D&PID_5702",
            "VID_048D&PID_8297",
            "VID_048D&PID_8950",
            "VID_048D&PID_5711"
        };

        private static readonly object _gate = new object();
        private static bool _hasLastReset;
        private static long _lastResetTicks;

        [DllImport("cfgmgr32.dll", CharSet = CharSet.Unicode)]
        private static extern uint CM_Locate_DevNodeW(out uint pdnDevInst, string pDeviceID, uint ulFlags);

        public static string RunJson()
        {
            lock (_gate)
            {
                long nowTicks = Stopwatch.GetTimestamp();
                if (_hasLastReset)
                {
                    double elapsed = (double)(nowTicks - _lastResetTicks) / Stopwatch.Frequency;
                    if (elapsed < CooldownSeconds)
                    {
                        return ErrorJson("wait a moment");
                    }
                }

                List<string> instances = FindPresentDeviceIds();
                if (instances.Count == 0)
                {
                    return ErrorJson("no lighting chip found");
                }

                string pnputil = PnputilPath();
                if (!File.Exists(pnputil))
                {
                    return ErrorJson("pnputil not found");
                }

                _hasLastReset = true;
                _lastResetTicks = Stopwatch.GetTimestamp();

                int resetCount = 0;
                foreach (string instanceId in instances)
                {
                    string err = RestartDevice(pnputil, instanceId);
                    if (err != null)
                    {
                        return ErrorJson(err);
                    }
                    resetCount++;
                }

                return "{\"ok\":true,\"reset\":" + resetCount.ToString(CultureInfo.InvariantCulture) + "}";
            }
        }

        private static List<string> FindPresentDeviceIds()
        {
            var found = new List<string>();
            using (RegistryKey hklm = RegistryKey.OpenBaseKey(RegistryHive.LocalMachine, RegistryView.Registry64))
            using (RegistryKey usb = hklm.OpenSubKey(@"SYSTEM\CurrentControlSet\Enum\USB"))
            {
                if (usb == null) return found;

                foreach (string subKeyName in usb.GetSubKeyNames())
                {
                    if (!IsExactTargetKey(subKeyName)) continue;
                    using (RegistryKey vidPidKey = usb.OpenSubKey(subKeyName))
                    {
                        if (vidPidKey == null) continue;
                        foreach (string instanceName in vidPidKey.GetSubKeyNames())
                        {
                            if (string.IsNullOrEmpty(instanceName)
                                || instanceName.IndexOfAny(new[] { '"', '\r', '\n' }) >= 0)
                            {
                                continue;
                            }
                            string instanceId = @"USB\" + subKeyName + @"\" + instanceName;
                            if (IsDevicePresent(instanceId))
                            {
                                found.Add(instanceId);
                            }
                        }
                    }
                }
            }
            return found;
        }

        private static bool IsExactTargetKey(string name)
        {
            for (int i = 0; i < TargetUsbKeys.Length; i++)
            {
                if (string.Equals(name, TargetUsbKeys[i], StringComparison.OrdinalIgnoreCase))
                {
                    return true;
                }
            }
            return false;
        }

        private static bool IsDevicePresent(string instanceId)
        {
            uint devInst;
            return CM_Locate_DevNodeW(out devInst, instanceId, CmLocateDevnodeNormal) == CrSuccess;
        }

        private static string PnputilPath()
        {
            string root = Environment.GetEnvironmentVariable("SystemRoot");
            if (string.IsNullOrEmpty(root))
            {
                root = Environment.GetFolderPath(Environment.SpecialFolder.Windows);
            }
            return Path.Combine(root, "System32", "pnputil.exe");
        }

        private static string RestartDevice(string pnputil, string instanceId)
        {
            var psi = new ProcessStartInfo
            {
                FileName = pnputil,
                Arguments = "/restart-device \"" + instanceId + "\"",
                UseShellExecute = false,
                CreateNoWindow = true
            };
            using (Process proc = Process.Start(psi))
            {
                if (proc == null)
                {
                    return "could not start pnputil";
                }
                if (!proc.WaitForExit(PnputilTimeoutMs))
                {
                    try { proc.Kill(); } catch (Exception) { }
                    return "pnputil timed out";
                }
                int code = proc.ExitCode;
                if (code == 3010)
                {
                    return "pnputil exit code 3010 (restart needed)";
                }
                if (code != 0)
                {
                    return "pnputil exit code " + code.ToString(CultureInfo.InvariantCulture);
                }
                return null;
            }
        }

        private static string ErrorJson(string reason)
        {
            return "{\"ok\":false,\"error\":" + FanEngine.Quote(reason) + "}";
        }
    }
}

$ErrorActionPreference = 'Stop'

Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Threading.Tasks;

public static class LanScan
{
    public static string[] Scan(string prefix, int start, int end, int pingTimeoutMs, int tcpTimeoutMs)
    {
        List<string> ips = new List<string>();
        for (int i = start; i <= end; i++) ips.Add(prefix + i.ToString());

        bool[] pingOk = new bool[ips.Count];
        Task<PingReply>[] tasks = new Task<PingReply>[ips.Count];
        Ping[] pings = new Ping[ips.Count];
        for (int i = 0; i < ips.Count; i++)
        {
            pings[i] = new Ping();
            tasks[i] = pings[i].SendPingAsync(ips[i], pingTimeoutMs);
        }
        try { Task.WaitAll(tasks, pingTimeoutMs + 4000); } catch { }
        for (int i = 0; i < ips.Count; i++)
        {
            try
            {
                if (tasks[i].Status == TaskStatus.RanToCompletion && tasks[i].Result.Status == IPStatus.Success)
                    pingOk[i] = true;
            }
            catch { }
            try { pings[i].Dispose(); } catch { }
        }

        int[] ports = new int[] { 445, 3389, 135, 139 };
        bool[,] open = new bool[ips.Count, ports.Length];
        Parallel.For(0, ips.Count, new ParallelOptions { MaxDegreeOfParallelism = 64 }, delegate(int i)
        {
            for (int p = 0; p < ports.Length; p++)
            {
                try
                {
                    using (TcpClient c = new TcpClient())
                    {
                        IAsyncResult ar = c.BeginConnect(ips[i], ports[p], null, null);
                        if (ar.AsyncWaitHandle.WaitOne(tcpTimeoutMs, false) && c.Connected)
                        {
                            c.EndConnect(ar);
                            open[i, p] = true;
                        }
                    }
                }
                catch { }
            }
        });

        List<string> lines = new List<string>();
        for (int i = 0; i < ips.Count; i++)
        {
            bool any = pingOk[i];
            for (int p = 0; p < ports.Length; p++) any |= open[i, p];
            if (!any) continue;
            lines.Add(string.Format("{0}|{1}|{2}|{3}|{4}|{5}",
                ips[i],
                pingOk[i] ? "1" : "0",
                open[i, 0] ? "1" : "0",
                open[i, 1] ? "1" : "0",
                open[i, 2] ? "1" : "0",
                open[i, 3] ? "1" : "0"));
        }
        return lines.ToArray();
    }
}
'@

$lines = [LanScan]::Scan('192.168.0.', 1, 254, 700, 250)
Write-Output ("FOUND=" + $lines.Length)
$lines

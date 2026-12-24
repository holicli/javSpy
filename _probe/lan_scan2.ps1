$ErrorActionPreference = 'Stop'

Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.Net;
using System.Net.Sockets;
using System.Threading.Tasks;

public static class LanScan2
{
    public static string[] Scan(string prefix, int start, int end, int tcpTimeoutMs)
    {
        List<string> ips = new List<string>();
        for (int i = start; i <= end; i++) ips.Add(prefix + i.ToString());

        int[] ports = new int[] { 445, 3389, 135, 139, 5357, 7680 };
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
            bool any = false;
            for (int p = 0; p < ports.Length; p++) any |= open[i, p];
            if (!any) continue;
            lines.Add(string.Format("{0}|{1}|{2}|{3}|{4}|{5}|{6}",
                ips[i],
                open[i, 0] ? "445" : "",
                open[i, 1] ? "3389" : "",
                open[i, 2] ? "135" : "",
                open[i, 3] ? "139" : "",
                open[i, 4] ? "5357" : "",
                open[i, 5] ? "7680" : ""));
        }
        return lines.ToArray();
    }
}
'@

$lines = [LanScan2]::Scan('192.168.0.', 1, 254, 250)
Write-Output ("FOUND=" + $lines.Length)
$lines

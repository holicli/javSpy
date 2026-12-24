$ErrorActionPreference = 'Stop'

$probe = @'
<?xml version="1.0" encoding="utf-8"?>
<soap:Envelope xmlns:soap="http://www.w3.org/2003/05/soap-envelope" xmlns:wsa="http://schemas.xmlsoap.org/ws/2004/08/addressing" xmlns:wsd="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:wsdp="http://schemas.xmlsoap.org/ws/2006/02/devprof">
  <soap:Header>
    <wsa:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</wsa:To>
    <wsa:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</wsa:Action>
    <wsa:MessageID>urn:uuid:11111111-2222-3333-4444-555555555555</wsa:MessageID>
  </soap:Header>
  <soap:Body>
    <wsd:Probe>
      <wsd:Types>wsdp:Device</wsd:Types>
    </wsd:Probe>
  </soap:Body>
</soap:Envelope>
'@

$udp = New-Object System.Net.Sockets.UdpClient
$udp.Client.SetSocketOption([System.Net.Sockets.SocketOptionLevel]::Socket, [System.Net.Sockets.SocketOptionName]::ReuseAddress, $true)
$udp.Client.Bind((New-Object System.Net.IPEndPoint([System.Net.IPAddress]::Any, 0)))
$udp.JoinMulticastGroup([System.Net.IPAddress]'239.255.255.250')
$udp.Client.ReceiveTimeout = 500

$bytes = [Text.Encoding]::UTF8.GetBytes($probe)
$target = New-Object System.Net.IPEndPoint([System.Net.IPAddress]'239.255.255.250', 3702)
[void]$udp.Send($bytes, $bytes.Length, $target)

$seen = @{}
$deadline = [DateTime]::UtcNow.AddSeconds(5)
while ([DateTime]::UtcNow -lt $deadline) {
    try {
        $remote = New-Object System.Net.IPEndPoint([System.Net.IPAddress]::Any, 0)
        $data = $udp.Receive([ref]$remote)
        $xml = [Text.Encoding]::UTF8.GetString($data)
        $types = ([regex]::Match($xml, '<[^>]*Types[^>]*>(.*?)</[^>]*Types>', 'Singleline')).Groups[1].Value
        $addrs = ([regex]::Match($xml, '<[^>]*XAddrs[^>]*>(.*?)</[^>]*XAddrs>', 'Singleline')).Groups[1].Value
        $scopes = ([regex]::Match($xml, '<[^>]*Scopes[^>]*>(.*?)</[^>]*Scopes>', 'Singleline')).Groups[1].Value
        $ip = $remote.Address.ToString()
        if (-not $seen.ContainsKey($ip)) {
            $seen[$ip] = [pscustomobject]@{
                IP = $ip
                Types = ($types -replace '\s+', ' ').Trim()
                XAddrs = ($addrs -replace '\s+', ' ').Trim()
                Scopes = ($scopes -replace '\s+', ' ').Trim()
            }
        }
    } catch [System.Net.Sockets.SocketException] {
        if ($_.Exception.SocketErrorCode -ne [System.Net.Sockets.SocketError]::TimedOut) { throw }
    }
}
$udp.Close()

if ($seen.Count -eq 0) { Write-Output 'NO_WS_DISCOVERY_RESPONSES' }
$seen.Values | Sort-Object IP | Format-List

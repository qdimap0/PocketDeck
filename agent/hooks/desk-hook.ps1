# desk-hook.ps1 - forwards Claude Code hook events to the PocketDeck Agent (127.0.0.1:47803).
# Silent no-op when the agent is not running (for example on a PC without it): exits 0, prints nothing,
# so Claude Code behaves exactly as without hooks. Only PermissionRequest waits for an answer.
$ErrorActionPreference = 'SilentlyContinue'
[Console]::InputEncoding = [Text.Encoding]::UTF8
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$body = [Console]::In.ReadToEnd()
$wait = if ($body -match '"hook_event_name"\s*:\s*"PermissionRequest"') { 320 } else { 3 }
try {
    $probe = New-Object System.Net.Sockets.TcpClient
    $ok = $probe.ConnectAsync('127.0.0.1', 47803).Wait(300)
    $probe.Close()
    if (-not $ok) { exit 0 }
    $r = Invoke-WebRequest -UseBasicParsing -Uri 'http://127.0.0.1:47803/api/hook' -Method Post `
        -Body ([Text.Encoding]::UTF8.GetBytes($body)) -ContentType 'application/json; charset=utf-8' -TimeoutSec $wait
    $text = [Text.Encoding]::UTF8.GetString($r.RawContentStream.ToArray())
    if ($text -and $text.Trim() -ne '{}') { [Console]::Out.Write($text) }
} catch {}
exit 0

# Private HTTPS pairing

For QiYan 1.13.0 or later, use the [built-in phone-only HTTPS listener](https://github.com/O123O/qiyan-bot/blob/main/docs/android.md#phone-only-https). The separate helper described here is available for older servers. Run only one listener on the chosen address and port.

The QiYan server keeps its normal loopback listener. Choose one connection method per server.

- With a certificate Android already trusts, use your existing HTTPS reverse proxy and the Web UI pairing flow. The proxy must pass WebSocket upgrades and the Authorization header.
- With a private certificate, Android 0.7.2 and later can trust one exact server certificate for one pairing. The optional helper below exposes the mobile API over HTTPS and leaves owner controls on loopback. It also prints a pairing QR code in a trusted terminal. No phone-wide certificate installation is required.

The phone must be able to resolve the hostname and reach it over Wi-Fi or VPN. For a remote server, use the hostname provided by your VPN DNS. A LAN-only `.local` name may not work across VPNs. Changing the server IP under a stable hostname is fine. Update the listener and firewall if the bind address or subnet changes.

## Set up a private listener

Use QiYan 1.12.0 or later with its authenticated Web UI running on loopback port 9520, Node.js 22 or later, OpenSSL and qrencode. Run as the QiYan user. The examples use documentation addresses. Replace them with your own hostname, local interface IPv4 address and permitted client network. Use the narrowest practical subnet and restrict TCP 9443 to the intended interface in the firewall.

From the Android repository, generate a dedicated leaf certificate once. Keep the key and certificate outside the repository. A new certificate requires re-pairing.

```sh
(
  set -eu
  umask 077
  name=worker.vpn.example
  dir="$HOME/.config/qiyan-bot/https"
  mkdir -p "$dir"
  test ! -e "$dir/server.key" && test ! -e "$dir/server.crt" || exit 1
  printf '%s\n' "$name" > "$dir/hostname"
  openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -noenc \
    -keyout "$dir/server.key" -out "$dir/server.crt" -days 730 \
    -subj '/CN=QiYan' -addext "subjectAltName=DNS:$name" \
    -addext 'basicConstraints=critical,CA:FALSE' \
    -addext 'extendedKeyUsage=serverAuth' -addext 'keyUsage=critical,digitalSignature'
)
node tools/private-https.mjs serve 192.0.2.10 192.0.2.0/24
```

Run the listener under a process manager if it should survive logout. Bind only to the intended LAN or VPN interface. The helper uses IPv4. Use an existing managed proxy instead if you need IPv6. Keep the same certificate on the proxy when using the pairing helper.

## Pair and verify

1. On the server in a private terminal, run `node tools/private-https.mjs pair`. Keep the QR code private. The code expires in 60 seconds. Avoid recording terminal output.
2. In QiYan, scan the QR code and check the hostname. Allow local network access if prompted. Only accept a private certificate from a server you control.
3. In the authenticated Web UI on loopback, open **Linked devices** and compare the code with the phone. Approve the matching request with the intended permissions. Starting another invitation replaces the current one.
4. Confirm conversations load. To enable optional push, follow the [FCM guide](https://github.com/O123O/qiyan-bot/blob/main/docs/android.md). Push can arrive outside your VPN. Opening a conversation requires connectivity to the server.

Keep the key private and check the certificate expiry with `openssl x509 -in ~/.config/qiyan-bot/https/server.crt -noout -enddate`. If the app reports a certificate problem, check the server, hostname, clock and certificate before trusting a replacement. Revoke the old device in the Web UI and pair again after certificate rotation. The app never falls back to unencrypted LAN traffic.

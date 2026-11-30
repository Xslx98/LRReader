# Security Policy

## Supported versions

Only the latest release receives security fixes. The in-app updater offers it
automatically; please update before reporting.

## Reporting a vulnerability

Please report vulnerabilities privately through GitHub:
**Security → Report a vulnerability** on this repository
(<https://github.com/Xslx98/LRReader/security/advisories/new>).
Do not open a public issue for a security problem.

Include what you can of:

- the app version (Settings → About) and Android version;
- the steps to reproduce, or a proof of concept;
- the impact you expect (for example, which data an attacker could read or change).

You can expect an acknowledgement within a week. Fixed issues are credited in
the release notes unless you ask otherwise.

## Verifying a release

Release APKs are signed with one certificate. Its SHA-256 digest is

```
FA:C9:3B:C9:78:5A:35:B4:6D:33:96:87:29:93:34:81:AB:EC:50:E0:32:84:30:74:91:E8:C0:ED:11:D7:21:A8
```

Check a downloaded APK with `apksigner verify --print-certs <apk>` (Android SDK
build-tools): the `Signer #1 certificate SHA-256 digest` line must show the
same value, without the colons. Android itself refuses an update signed with a
different certificate, so this matters most for a first install.

## Scope

In scope: this app and its handling of server credentials (API keys),
cleartext/LAN connections, the app lock, downloaded files and the in-app updater.

Out of scope: vulnerabilities in the LANraragi server itself; please report
those to the [LANraragi project](https://github.com/Difegue/LANraragi).

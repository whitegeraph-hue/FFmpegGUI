# The release signing key

`ffmpeggui-release-key.tar.enc` holds the Android signing key every build of this
app that goes to a phone is signed with. Without that key, a new build cannot be
installed over the one already on the phone; Android refuses it and the app has to
be uninstalled first, which also deletes the projects stored inside it.

The file is safe to publish here: it is encrypted, and the passphrase is not in
this repository.

- Cipher: AES-256-CBC, key derived from the passphrase with PBKDF2 (300000
  iterations, random salt), written by OpenSSL 3.
- Inside, once decrypted: a tar archive with `ffmpeggui-release.jks` (PKCS12,
  alias `ffmpeggui`) and a short text file naming the keystore's own password.
- Certificate SHA-256 of the key:
  `93990AAD232118E2D7EC0D89FBE552349E8829FB7B8440A967484A582373AA4D`

## Restoring it

The passphrase is in the owner's vault as the login entry named
**"FFmpegGUI signing key passphrase"**. Copy it into a file (one approval, one
file, deleted afterwards), then:

```sh
openssl enc -d -aes-256-cbc -pbkdf2 -iter 300000 \
  -in signing/ffmpeggui-release-key.tar.enc \
  -out /tmp/keybundle.tar -pass file:/tmp/passphrase.txt
tar -xf /tmp/keybundle.tar -C /tmp/restored
# /tmp/restored/ffmpeggui-release.jks is the keystore;
# /tmp/restored/inside.txt names its password.
```

Then sign the release APK and check the certificate matches the fingerprint
above:

```sh
# apksigner reads one password per file and stops at the end of it, so the
# keystore password goes in two files, each on one line with a trailing newline.
printf '%s\n' "$KEYSTORE_PASSWORD" > /tmp/ks1.txt
printf '%s\n' "$KEYSTORE_PASSWORD" > /tmp/ks2.txt
apksigner sign --ks /tmp/restored/ffmpeggui-release.jks --ks-key-alias ffmpeggui \
  --ks-pass file:/tmp/ks1.txt --key-pass file:/tmp/ks2.txt \
  --out app-signed.apk app-release-unsigned.apk
apksigner verify --print-certs app-signed.apk
rm -f /tmp/ks1.txt /tmp/ks2.txt /tmp/passphrase.txt
```

Restoring this way was tested on 2026-12-10: the decrypted keystore signed a
release APK and `apksigner` reported the fingerprint above.

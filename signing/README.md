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
apksigner sign --ks /tmp/restored/ffmpeggui-release.jks --ks-key-alias ffmpeggui \
  --ks-pass file:/tmp/keystorepass.txt --key-pass file:/tmp/keystorepass.txt \
  --out app-signed.apk app-release-unsigned.apk
apksigner verify --print-certs app-signed.apk
```

Both password files need a trailing newline for `apksigner`, and both are deleted
afterwards.

# 内置离线 MFi 身份（不入库）

App 首次启动时会由 `CarPlayBundledIdentity.seed(context)` 把这两份文件从 `assets/offline-mfi/` 复制到应用私有目录
（`filesDir/carplay/certificate.p7b` 与 `filesDir/carplay/identity.pk8`），从而无需 MFi 芯片 / 手动导入即可启用
原生 CarPlay。若用户自己导入过身份，则不会被覆盖。

**出于合规与安全考虑，本仓库不提交这两份文件**（`.gitignore` 已忽略 `*.p7b` / `*.pk8`）。它们是第三方公开固件中提取的
**实验性身份，并非 Apple 认证身份**，私钥可被任何人提取，请勿公开分发或用于商业用途。

## 如何自备（本地构建前）

方式一：自行从带离线 MFi 身份的公开 APK 中提取（例如 DiPlay 的 release APK 内的 `assets/offline-mfi/`）：

```bash
unzip -j <some-release.apk> 'assets/offline-mfi/*' -d app/src/main/assets/offline-mfi/
# 得到：certificate.p7b（PKCS#7 证书链，Apple Accessories 签发）与 identity.pk8（PKCS#8 EC P-256 私钥）
```

方式二：向 Apple MFi 授权渠道获取的自有身份（更推荐，若你持有）。

方式三：完全不内置——编译不带这两份文件的 APK，安装后在 App 内「设置 → Apple CarPlay → 导入证书和密钥」手动导入。

## 格式要求（与 `CarPlayIdentityImport.parse` 一致）

- `certificate.p7b`：DER 编码的 PKCS#7 `SIGNED_DATA`，内含 Apple Accessories 证书；
- `identity.pk8`：DER 编码的 PKCS#8 EC P-256 私钥，且与证书公钥配对（可用 `openssl x509 -pubkey` 与 `openssl pkey -pubout` 比较哈希验证）。

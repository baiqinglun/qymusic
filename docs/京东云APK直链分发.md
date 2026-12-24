# 京东云 APK 直链分发

目标：把 `QYMusic-<版本>-<时间戳>.apk` 放到京东云上，拿到一个能直接下载的 URL
（浏览器打开就下、DownloadManager 也能下），填进 `apk/latest.json` 的 `apkUrl`。

## 0. 先看清真正的卡点

「把文件放上服务器」不是问题，**「能不能直接下载」才是**：

- 国内云厂商的对象存储**默认域名**都受安全策略约束，APK 这类可安装包默认被拦。
  阿里云 OSS 实测返回 `400 ApkDownloadForbidden`（2026-11-11 踩过），京东云的对象存储
  （OSS）同样是「默认域名只供调试、正式分发要绑自定义域名」的路子。**换一家云不解决问题。**
- 所以只有两条可行路线：

| 路线 | 需要域名 | 需要备案 | 适合 |
| --- | --- | --- | --- |
| A. 云主机 + Nginx，走 `http://<公网IP>:8080/...` | 不用 | 不用 | 最快、最省钱，个人分发够用 |
| B. 对象存储 + 自定义域名（CNAME），或 CDN 回源 | 要 | 大陆地域要备案 | 要 HTTPS、要长期稳定、量大 |

应用侧改动很小：主更新源（阿里云香港 OSS 上的 `latest.json`）只放 JSON，JSON 不受 APK 策略限制，
**只换 `apkUrl` 就够了，不用发新版本**。

---

## 方案 A：京东云轻量云主机 + Nginx（推荐先走这条）

### A1. 买机器

- 京东云控制台 → 轻量云主机：1C2G / Ubuntu 22.04 或 Debian 12，带宽 3 Mbps 起步（APK 约 17.5 MB，
  2 Mbps 大概 70 秒下完），地域选离用户近的大陆节点。
- 记下公网 IP；控制台「防火墙」页放行 **TCP 8080**（或 80）。如果用的是云主机 ECS，
  对应去「安全组」放行。Ubuntu 自带 ufw 默认是关的，不放心就 `sudo ufw allow 8080/tcp`。

### A2. 装 Nginx、建目录

```bash
sudo apt update && sudo apt install -y nginx
sudo mkdir -p /var/www/apk
sudo chown -R www-data:www-data /var/www/apk
```

### A3. 站点配置

`/etc/nginx/conf.d/apk.conf`：

```nginx
server {
    listen 8080;
    server_name _;
    root /var/www/apk;
    autoindex off;                      # 不列目录，只给已知文件名

    # 版本清单：短缓存，改了立刻生效
    location = /latest.json {
        default_type application/json;
        add_header Cache-Control "no-cache, no-store";
        try_files $uri =404;
    }

    # 安装包：正确的 MIME + 强制下载，浏览器才不会把它当文本打开
    location ~* ^/QYMusic-[^/]+\.apk$ {
        default_type application/vnd.android.package-archive;
        add_header Content-Disposition "attachment";
        add_header Cache-Control "public, max-age=31536000, immutable";
        try_files $uri =404;
    }

    location / { return 404; }
}
```

```bash
sudo nginx -t && sudo systemctl reload nginx
```

> Nginx 的 `mime.types` 里没有 `apk`，不写 `default_type` 会变成 `application/octet-stream`
> （DownloadManager 能下，但手机浏览器点开可能变乱码/被当压缩包）。Range 断点续传 Nginx 静态文件默认就支持。

### A4. 上传 APK

Windows 本机（PowerShell，系统自带 OpenSSH 客户端）：

```powershell
scp .\apk\QYMusic-1.2.1-202611132000.apk root@<公网IP>:/var/www/apk/
```

不想折腾命令行就用 WinSCP 或京东云控制台的「文件管理」上传。传到 `/var/www/apk/` 后
`chmod 644`、属主给 `www-data` 即可（A2 已建好目录权限，一般不用再动）。

### A5. 验证（必做，别跳过）

```bash
# 1) 状态码 / 大小 / 类型
curl -I http://<公网IP>:8080/QYMusic-1.2.1-202611132000.apk
#    HTTP/1.1 200 OK
#    Content-Length: 18350080
#    Content-Type: application/vnd.android.package-archive

# 2) 断点续传
curl -s -r 0-1023 -o /dev/null -w '%{http_code}\n' http://<公网IP>:8080/QYMusic-1.2.1-202611132000.apk
#    206
```

手机上用浏览器打开这个 URL，能弹「下载文件」并装到手机，才算链路通。

### A6. 安全提醒

- 只放行 8080，别把 22/80/443 全开；SSH 改成密钥登录。
- 目录里只放 APK 和 `latest.json`，别把整个工作区传上去。

---

## 方案 B：京东云对象存储 + 自定义域名

1. 对象存储控制台建 Bucket：**公共读**（私有桶要每次签名 URL，DownloadManager 用起来很别扭），
   地域选大陆节点。
2. 上传 APK 到 `updates/` 下，上传时把对象的 **Content-Type** 设为
   `application/vnd.android.package-archive`（控制台可改，OSS 对象元数据也支持）。
3. 绑定自定义域名：Bucket → 域名管理 → 绑定域名，把 `dl.example.com` CNAME 到 Bucket 的访问域名
   （以控制台「域名信息」为准，形如 `<bucket>.<region>.jdcloud-oss.com`）。
   **解析到大陆节点必须域名已备案**，否则解析会被拦；再挂一张免费 DV 证书开 HTTPS。
4. 验证：

```bash
curl -I https://dl.example.com/updates/QYMusic-1.2.1-202611132000.apk
#    200 + Content-Length + application/vnd.android.package-archive
```

> 直接拿默认域名（`<bucket>.<region>.jdcloud-oss.com`）当下载地址，APK 大概率回 400/403，
> 别赌——先 `curl -I` 看是不是 200 再说。香港/海外节点不要求备案，但延迟和稳定性另说。

---

## 应用侧怎么接

### 只换下载地址（零成本，推荐）

改 `apk/latest.json`：

```json
{
  "versionName": "1.2.1",
  "versionCode": 22,
  "notes": "1. ……",
  "apkUrl": "https://dl.example.com/updates/QYMusic-1.2.1-202611132000.apk"
}
```

注意：

- 去掉 `password` 字段（那是给网盘页用的，直链不需要）。
- `apkUrl` 必须是 **200 直出文件流**：302 跳到 HTML、403、要 Referer/防盗链白名单的链接，
  DownloadManager 都会失败（现象：下载进度 0 后失败 / 下到几 KB 的 html）。
- `http://` 明文可以用：`AndroidManifest.xml` 已设 `usesCleartextTraffic="true"`。
- URL 里不要有中文和空格。

### 把 `latest.json` 也搬到京东云

当前版本清单位于北京 OSS 桶 `mtl-updates` 的 `qy_music/qymusic_latest.json`，本地发布文件为
`apk/qymusic_latest.json`；本文其他 `latest.json` 路径为自建托管示例。
迁移时改 `AppUpdater.UPDATES_URL`，同时改 `AppUpdaterTest.updateSourceUsesMtlUpdatesManifest`
（它核对完整清单地址，不改单测必挂）。旧 `UPDATES_URL_LEGACY` 已移除。

---

## 每次发版的上传流程

```powershell
# 1) 出包（版本号已改好）
.\gradlew.bat assembleRelease

# 2) 改名归档
$ts = Get-Date -Format 'yyyyMMddHHmm'
Copy-Item .\app\build\outputs\apk\release\app-release.apk ".\apk\QYMusic-1.2.1-$ts.apk"

# 3) 上传
scp ".\apk\QYMusic-1.2.1-$ts.apk" root@<公网IP>:/var/www/apk/

# 4) 验证后再更新 latest.json 并上传它
```

## 验收清单

| 检查项 | 期望 |
| --- | --- |
| `curl -I <apk 直链>` | 200，`Content-Length` 与实际文件一致 |
| `curl -r 0-1023` | 206（支持断点续传） |
| 手机浏览器打开直链 | 弹下载，能装 |
| 应用「设置 → 检查更新 → 下载」 | 进度到 100% 并拉起安装器 |
| 覆盖安装 | 正常（applicationId 不变、签名一致） |

## 失败对照表

| 现象 | 原因 |
| --- | --- |
| 400 / 403 | 用了对象存储默认域名；或防盗链/Referer 校验；或私有桶未签名 |
| 下载到的是 HTML | `apkUrl` 填的是分享页而不是直链 |
| 进度 0 后失败 | 安全组/防火墙没放行端口；或服务端不支持 Range |
| 200 但装不上 | 签名不一致（release 用调试签名时正常）；或下载被截断（比对 Content-Length） |

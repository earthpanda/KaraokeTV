# 手机点歌与麦克风 · HTTPS 配对服务

**现有环境已部署，用户确认沿用当前域名和端口作为正式入口。** 常规开发沿用构建机上的项目配置，优先检查已部署服务和电视二维码。以下部署步骤供新环境和维护时使用。`https://mic.example.org` 是示例。仓库不硬编码实际地址，未配置地址的包会显示“暂未开放”。

## 用户看到什么

手机和电视接入可互访的家庭局域网。电视可用网线，手机连 Wi-Fi。电视显示一个二维码，iPhone 和 Android 都用相机扫同一个码，打开 H5，点“开启麦克风”并按系统提示授权。最多四部手机同时开麦，不用安装应用或信任电视证书。

- [浏览器麦克风接口](https://developer.mozilla.org/en-US/docs/Web/API/MediaDevices/getUserMedia)要求安全上下文和用户授权。服务器需提供系统认可、域名匹配、链完整且有效的 HTTPS 证书。若出现“连接非私人”或“不受信任”，停止连接并排查部署。网页无法替用户授权或消除系统警告。
- 手机可能另有本地网络授权。微信等内置浏览器可能限制录音、WebRTC 或丢失链接片段，应改用系统相机扫码并在 Safari 或 Android 系统浏览器打开。未实测的浏览器不能承诺支持。
- 打开网页、检查麦位、建立或重新协商连接需要两端能访问服务。已建立的音频和控制通过局域网 WebRTC 直连，不经服务器。电视使用 Wi-Fi 或以太网的私有 IPv4 地址，双方需要能互通 UDP。没有 STUN、TURN 或公网音频兜底。访客隔离、仅 IPv6、VPN 等环境需单独核查。

### 手机点歌

支持点歌的电视扫码后默认打开点歌页。可以查看推荐、搜索在线歌曲、浏览和搜索电视已导入的本地视频，以及查看当前歌曲和待唱列表。持有二维码、能与电视直连的人可以查看上述信息和加歌，请只在可信局域网分享二维码。没有播放任务时加歌会启动播放。手机点歌页不提供删除、切歌或调整顺序操作。断开麦克风只结束音频连接，关闭页面才退出点歌。

点歌使用独立的 WebRTC 数据连接，最多六个，和四个麦位分开。点歌无须录音权限。搜索和本地索引读取在电视后台完成，页面每次取 20 条。电视只接受从本次连接下发的临时编号，不接收播放地址。局域网内每三秒同步一次播放和队列状态。服务器不接收曲库列表或本地视频。旧版电视不支持点歌协商时网页保留开麦界面。

验收时先确认单独点歌不触发录音授权、不改变麦位或音乐音量，再在开麦期间切换三个页面并用第二部手机加歌。核对原有音频连接、接收计数、丢包、实际听感、当前歌曲和待唱顺序。模拟音轨只能检查传输，无法判断真人演唱的延时和回声。

## 上线准备

1. 准备一个 HTTPS 域名、DNS、受信任证书及自动续期、可长期运行 Node.js 的主机。对外端口必须在手机和电视网络中均可达。当前只支持域名根路径，同一源同时提供网页和配对 API。纯静态托管无法处理房间和长轮询。
2. 使用 Node.js 24，在同一目录部署 `server.mjs`、`phone_mic.html`、`pairing.js`。无第三方 npm 依赖。服务启动时把脚本嵌入页面并生成 CSP，更新任一文件后重启进程。不要单独托管 HTML 或让网关注入脚本。
3. 每套环境只运行 **一个 Node 进程**。房间在内存中，多进程随机分配请求会导致手机找不到电视。用低权限服务账号和进程管理器设置开机启动、异常重启与监控。
4. 两种 TLS 终止方式选一种。`MIC_ORIGIN` 填小写公开源，形如 `https://mic.example.org`，不能含尾斜杠、路径、账号、查询串、片段或默认的 `:443`。非标准端口须显式写入公开源，并同步调整代理 Host 和电视配置。

### 方式一 · 同机 Nginx 提供 HTTPS（推荐）

仅 Nginx 对外监听。手机和电视访问公开 HTTPS 地址，Nginx 从服务器内部访问同一台机器上的 Node。回环地址只用于这段内部通信。Node 校验 Host 和转发协议。不要给 Node 传证书变量。以下命令在部署文件目录执行，可将相同的环境变量交给进程管理器。

```sh
MIC_ORIGIN=https://mic.example.org MIC_PROXY=1 MIC_BIND=127.0.0.1 PORT=8734 node server.mjs
```

[反向代理](https://nginx.org/en/docs/http/ngx_http_proxy_module.html)示例，按实际证书路径修改。服务器内部回环端口不对外开放，手机和电视只访问 HTTPS。无需 WebSocket 升级。

```nginx
server {
    listen 443 ssl;
    server_name mic.example.org;
    ssl_certificate     /etc/ssl/mic/fullchain.pem;
    ssl_certificate_key /etc/ssl/mic/privkey.pem;
    ssl_protocols TLSv1.2 TLSv1.3;
    client_max_body_size 24k;

    location / {
        proxy_pass http://127.0.0.1:8734;
        proxy_http_version 1.1;
        proxy_set_header Connection "";
        proxy_set_header Host $http_host;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_set_header Authorization $http_authorization;
        proxy_set_header Origin $http_origin;
        proxy_set_header X-Mic-Room $http_x_mic_room;
        proxy_read_timeout 35s;
        proxy_buffering off;
        proxy_cache off;
    }
}
```

示例使用默认端口。使用其他端口时，同步修改 `listen`、`MIC_ORIGIN`、电视配置和检查命令，并保留请求 Host 中的端口。使用 `$http_host`，单用 `$host` 会丢失端口并导致配对接口返回 403。上线前限制来源连接数、开房频率和总请求频率，关闭敏感头、链接及正文日志。

部署时先对当前实例做 Nginx 配置检查，再重载。续期后需让 HTTPS 入口读取新证书。采用 systemd 启动时凭据快照的实例需重启该入口实例才会重新读取，核验对外证书指纹。不要给 API 增加重定向、登录页、缓存或交互式验证。代理模式直接访问本机端口且缺少正确转发头会返回 403。

### 方式二 · Node 直接提供 HTTPS

按主机权限安排绑定 443 或将公网 443 以 TCP 方式映射到进程。以下示例假设已完成 443 到 8734 的 TCP 映射。私钥只放在服务器，由运行账号读取，勿放入 APK 或仓库。

```sh
MIC_ORIGIN=https://mic.example.org MIC_BIND=0.0.0.0 PORT=8734 \
MIC_TLS_CERT=/etc/ssl/mic/fullchain.pem MIC_TLS_KEY=/etc/ssl/mic/privkey.pem \
node server.mjs
```

`MIC_PROXY` 默认关闭，`MIC_BIND` 默认 `127.0.0.1`，`PORT` 默认 8734。直接 TLS 模式下，Linux 更新 PEM 文件后可向该进程发送 SIGHUP 重读证书。确认外部实际拿到的新证书和完整链。

## 配置电视和验证

先从项目根目录运行服务端测试。测试使用 OpenSSL 临时生成回环测试证书，部署运行不需要该命令。再从可访问正式域名的网络检查线上响应，保留证书校验。

```sh
node --test mic-gateway/server.test.mjs
curl -fsS https://mic.example.org/healthz
curl -fsS -o /dev/null -w '%{http_code}\n' https://mic.example.org/
```

预期健康检查返回 `ok`，根页面直接返回 200。直接访问根地址出现“没有收到完整的连接信息”符合预期，真正开麦需要电视生成的完整二维码。健康检查不能证明配对和传声成功。

电视在构建时按优先级读取 `-PmicOrigin`、环境变量 `MIC_ORIGIN`、Gradle 属性 `karaokeTvMicOrigin`。本机第三项已在 Gradle 用户目录的 `gradle.properties` 配好。正常构建不传覆盖参数。换机器或接入 CI 时通过受控配置提供同一 HTTPS 源，包含端口。

```powershell
.\gradlew.bat --no-daemon :app:testDebugUnitTest :app:assembleDebug
```

- 输出为 `app/build/outputs/apk/debug/app-debug.apk`。先核对包名、签名、目标设备和构建来源，覆盖安装并比对已装 APK 的 SHA-256，保留原有数据。进入“唱一唱”，电视注册成功才会出码。
- 地址为空时不启动配对，界面显示“手机麦克风服务尚未配置”。更换域名、端口或由空地址切换到正式地址都需重打包。仅在原域名续期证书或更新兼容的 H5 无需换包。
- 回滚时将三个服务文件一起恢复到兼容版本后重启，验证注册及扫码。暂时停用可用空 `-PmicOrigin=` 重新构建。不要回退到局域网 HTTP、电视自签名证书或临时隧道。

## 信令、隐私和运维边界

| 接口 | 调用方及行为 |
| --- | --- |
| `GET /`、`GET /healthz` | 手机加载页面，监控检查进程 |
| `POST /v1/open`、`/v1/listen` | 电视持独立 Bearer 凭据注册房间，长轮询等待手机请求，单次最多 18 秒 |
| `POST /v1/pair` | 手机带同源 Origin 及 X-Mic-Room，发送加密的 ready、join 或 rejoin，等待回复最多 11 秒 |
| `POST /v1/answer`、`/v1/close` | 电视返回加密结果或结束房间。异常退出后约 45 秒无续约则过期 |

二维码格式为 `https://<域名>/#v1.<房间标识>.<配对密钥>`。[URL 片段](https://developer.mozilla.org/en-US/docs/Web/URI/Reference/Fragment)不会随首次网页请求提交。H5 只发送房间标识、请求编号和 AES-GCM 加密的配对内容。电视的房间管理凭据与配对密钥分离。服务能看到网络来源、连接时间、请求大小、房间标识及电视的管理凭据。网页代码由服务分发，必须保护发布权限和服务器，禁止添加第三方脚本或采集完整链接。

建立连接后，语音通过 WebRTC 音轨、调音和心跳通过 DataChannel 传输。电视保存手动调整的默认值。当前服务不处理录音、不写配对数据库。避免在访问日志、监控、截图、工单中记录完整二维码、Authorization、头部标识、SDP 或请求体。持码者可发起配对，移除针对本次手机会话，重新扫码可再加入。如需作废整张码，在电视结束连接再重新开启。

单进程保护上限为 1024 个房间、每房间 8 个待处理请求、全局 512 个待处理请求、2048 个连接、请求体 24 KiB。**这些是限制值，未做生产容量验证。** 当前没有设备账号准入。公网开放前在入口按来源和接口配置限流，尤其是开房请求，避免影响正常长轮询。监测活跃连接、超时、429、5xx、证书有效期和进程重启。扩大规模前需设计跨实例房间路由或共享状态并压测。

## 联调清单

| 场景 | 预期结果 |
| --- | --- |
| 首次扫码 | iPhone 相机 → Safari、Android 相机 → 系统浏览器分别测试。校验证书正常，用户点开麦才申请录音，拒绝后可按引导重试。微信内单独验证，不支持时用系统相机 |
| 局域网连接 | 电视收到真实人声，确认选中的 ICE 地址为本地 UDP，测试有线电视和 Wi-Fi 手机。记录声音延迟、回声、混响、伴奏与人声比例 |
| 多部手机 | 同一个码依次和同时接入四部，第五部提示满员。核对麦位、静音、手动调音、重启后默认值、电视移除、断线提示和麦位复用 |
| 仅配对服务中断 | 保持局域网可用，暂停测试服务至少 30 秒。电视检测失败后收码并重试，已连接手机能继续传声和静音。服务恢复后同一电视会话重新出码并允许新连接 |
| 手机或电视网络变化 | 验证手机切后台、锁屏、恢复、Wi-Fi 断开重连。电视地址改变后重新配对。结束电视会话后旧码失效 |
| 故障定位 | 无二维码先查构建地址、电视网络、证书和代理。403 查 Host、转发协议、Origin 和认证头。410 查房间过期与多实例。504 查电视轮询。网页可开但没有人声时查录音授权、本地网络权限、UDP 互访和音量 |

将验证日期、构建来源、系统与浏览器版本、通过及未通过项更新到[工作交接](../工作交接.md)。原始日志、设备身份和带码截图只留在私有验证目录。

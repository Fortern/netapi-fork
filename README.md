# netapi

allmusic 音乐api示范

## 播放VIP歌曲
1. 手机号创建网易云账户并购买网易云音乐VIP
2. 在给自己服务器管理员权限
   - paper/folia 服务器给自己op
   - forge/fabric/neoforge 服务器给自己等级权限2
   - velocity 需要配置文件写上自己的游戏名
3. 使用支持安装插件的浏览器，打开music.163.com登录账户
4. 给浏览器安装插件 https://cookie-editor.com/
5. 打开插件，然后复制cookie，选择json
![](./img/pic1.png)
6. 打开插件配置文件，覆盖`cookie.json`，输入/music reload

## 自动续期

启动和 `/music reload` 时检查登录，之后每小时检查一次。首次使用或换入新的 `MUSIC_U` 后，登录有效就会尝试续期。

续期成功后，netapi 在 `cookie.json` 同目录的 `netapi-last-refresh.json` 中记录成功时间和 `MUSIC_U` 的 SHA-256 摘要。
同一份凭据在 24 小时内不会重复续期，重启服务器也保留剩余时间。

接口明确拒绝或未下发 `MUSIC_U` 时，等待 24 小时再试。这个等待时间只保存在内存里，`/music reload` 会保留，重启后可以重试。

故障首次出现、原因变化和恢复时各提示一次。续期失败会显示接口返回的错误码（如 `bizCode=400`）。
只有账号检查确认退出并提示“账号已退出”时，才需要重新导出 `cookie.json` 并执行 `/music reload`。

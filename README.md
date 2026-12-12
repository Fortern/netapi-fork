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

netapi 每小时检查账号状态，满 24 小时后尝试续期。`/music reload` 会保留这个间隔。服务端重启后，会立即尝试续期。

正常检查和续期保持静默。同一故障只提示一次，恢复后提示一次。“续期未收到 MUSIC_U（200）”表示账号检查通过，但续期接口没有下发登录 Cookie，netapi 会每小时重试。看到“账号已退出”时，再更新 `cookie.json` 并执行 `/music reload`。

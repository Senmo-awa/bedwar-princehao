# 起床战争王子豪

一个 Fabric 客户端模组：按自定义按键或玩家死亡时，从文本文件中随机发送一条聊天消息。支持在游戏内用 `/wangzihao` 指令热修改配置。

## 安装

1. 安装对应 Minecraft 版本的 [Fabric Loader](https://fabricmc.net/) 和 Fabric API。
2. 从 [Releases](https://github.com/Senmo-awa/bedwar-princehao/releases) 下载与你游戏版本一致的 JAR，放入 `mods` 文件夹。
3. 启动游戏。

支持版本：`1.21.11`、`26.1`、`26.1.1`、`26.1.2`、`26.2`、`26.3`、`26.4`、`26.4.1`。

## 使用

首次启动会生成 `config/bedwar-princehao/` 文件夹：

- `按键触发文本.txt`：按键触发的候选文本。
- `死亡文本.txt`：死亡时触发的候选文本。
- `config.properties`：模组配置。

按键默认未绑定。进入 **选项 → 控制 → 按键绑定**，找到分类 **起床战争王子豪**，为 **一键开豪** 设置按键。

两份文本文件每行一条候选内容，空行和 `#` 开头的行会被忽略，触发时随机选择一条。文本中的 `{自己的玩家名}` 会自动替换为当前玩家的游戏昵称。以 `/` 开头的行会作为命令发送，否则作为普通聊天消息发送。

## 配置

`config.properties` 默认内容如下：

```properties
prefix=!
deathTextPrefix=false
keyTextPrefix=true
autoSendDeathText=true
```

- `prefix`：普通聊天消息使用的自定义前缀。
- `deathTextPrefix`：死亡文本是否添加前缀，默认关闭。
- `keyTextPrefix`：按键文本是否添加前缀，默认开启。
- `autoSendDeathText`：是否启用死亡文本自动发送，默认开启。

修改文件后，可在游戏内执行 `/wangzihao reload` 使其生效。

## 游戏内指令

以下均为客户端指令，在聊天框输入即可，只会修改本地配置：

| 指令 | 作用 |
| --- | --- |
| `/wangzihao` 或 `/wangzihao status` | 查看当前配置 |
| `/wangzihao reload` | 重新加载配置和两份文本文件 |
| `/wangzihao prefix <前缀>` | 修改并保存自定义前缀 |
| `/wangzihao keyprefix <true\|false>` | 开关按键文本前缀 |
| `/wangzihao deathprefix <true\|false>` | 开关死亡文本前缀 |
| `/wangzihao autodeath <true\|false>` | 开关死亡自动发送 |

## 许可

本项目使用 [MIT License](LICENSE) 开源。

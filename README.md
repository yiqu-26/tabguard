# TabGuard - Minecraft 1.8.9 Tab 补全保护

作者：yiqu

防止玩家用 Tab 补全扒服务器装了什么插件、有哪些命令。

## 规则

- 玩家正常输入指令**不受影响**
- 所有指令的 Tab 补全默认被清空（插件名、子命令、参数选项都看不到）
- **在线玩家名字**的补全保留（例如 `/msg <Tab>`、`/tp <Tab>` 仍能选人）
- 白名单里的指令补全**完全放行**（例如把 `pay` 加进白名单，`/pay <Tab>` 就正常补全）
- 拥有 `tabguard.bypass` 权限（默认 OP）不受任何限制

实现方式：netty 层拦截客户端 Tab 请求与服务端补全回包，非白名单指令只保留玩家名。

## 配置

`plugins/TabGuard/config.yml`

```yaml
whitelist:
  - pay
  - msg
  - tell
  - tpa
  - tpaccept

keep-player-names: true      # 非白名单指令是否保留玩家名补全
bypass-permission: tabguard.bypass
```

## 指令（需要 OP / tabguard.admin）

| 指令 | 说明 |
| --- | --- |
| `/tabguard help` | 帮助 |
| `/tabguard list` | 查看补全白名单 |
| `/tabguard add <指令>` | 放行某条指令的补全 |
| `/tabguard remove <指令>` | 移除白名单 |
| `/tabguard reload` | 重载 config.yml |

`add/remove` 会自动写回 config.yml。

## 源码分享

- GitHub 仓库：https://github.com/yiqu-26/tabguard
- 别人可以直接打开仓库页面，点 `Code` → `Download ZIP` 下载全部源码
- 会用 git 的人可以 `git clone https://github.com/yiqu-26/tabguard.git`
- 编译：用 JDK 8，`javac -encoding UTF-8 -cp 服务端.jar -d out src/**/*.java`，再把 `plugin.yml`、`config.yml` 和 `out` 一起打成 jar

## 说明

- 客户端输入 `/` 时的命令列表补全也会被清空，玩家只能靠自己记住指令，或看服务器给的提示
- 玩家名补全基于在线列表，退出的玩家不会出现在补全里

# 任务 2026-12-11-deploy-force

- 状态：已完成
- 白名单（只允许改这些）：
  - kunzz-vps-update.sh
  - docs/tasks/2026-12-11-deploy-force.md
- 明确不碰：kunzz-vps-update.bat、backend/**、inventory-system/**、website/**、CHANGELOG.md
- 计划推送分支：main

## 背景

2026-12-11 货品锁（87d7746）上线时，服务器代码已被另一个部署先 `git merge` 到 87d7746
（只更新了后台前端）。再跑部署脚本时，脚本只比较「本次 pull 前 → 后」，得到「没有新提交」，
跳过后端重编，线上后端一直是旧版 286230d，需要手工重编才生效。
同时每次运行都会把 app.jar 复制成 app.jar.bak，连跑两次不重编后 .bak 与线上同版本，失去回滚点。

## 改动

1. `--force backend|frontend|website|all`（逗号可多个）或环境变量 `FORCE=`：无改动也强制重编。
2. 每部分构建上线后记下 commit（`/opt/inventory/app.jar.commit`、`admin.commit`、`website.commit`），
   下次与「上次构建上线的版本」比较，而不是与 pull 前比较。没有记录时重建一次。
3. app.jar.bak 只在真要替换 jar 时才更新，并记下版本（`app.jar.bak.commit`）；
   强制重编同一版本时保留原有 .bak。
4. 结尾显示线上后端 / 后台前端 / 官网各自的版本，回滚命令注明回到哪个版本。

## 验证

本地用临时 git 仓库 + mvn/npm/systemctl 等桩命令跑了 10 个场景（首次、无改动、先 pull 未构建、
只改前端、各种 FORCE、同版本强制重编保留 .bak、正常更新后 .bak 为上一版）及本地参数解析，全部符合预期。

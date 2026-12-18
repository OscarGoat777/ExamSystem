# 奥斯卡在线考试系统

使用 Java 17、Spring Boot 4.0.6、Vue 3、Vite 和 MySQL 8.0。支持单选题、多选题、填空题和简答题。

## 建立本地数据库

启动本机 MySQL 服务，用 Navicat 或 MySQL 客户端以数据库管理员身份为本项目建立独立数据库和应用账号。将下面的示例密码替换为自己的强密码。

```sql
CREATE DATABASE IF NOT EXISTS exam_system CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER 'exam_app'@'127.0.0.1' IDENTIFIED BY 'REPLACE_WITH_YOUR_OWN_PASSWORD';
GRANT SELECT, INSERT, UPDATE, REFERENCES, CREATE ON exam_system.* TO 'exam_app'@'127.0.0.1';
```

后端启动时执行内置的 schema.sql 创建表。已有应用账号时，使用该账号和密码即可，无需重复创建。

## 启动后端

用 IDEA 打开 backend/pom.xml，项目 SDK 选 17，运行 local.exam.ExamApplication。在运行配置的 Environment variables 格式中填入下列变量。

| 环境变量 | 用途 |
| --- | --- |
| EXAM_DB_URL | 可选，默认 jdbc:mysql://127.0.0.1:3306/exam_system |
| EXAM_DB_USER | 可选，默认 exam_app |
| EXAM_DB_PASSWORD | 应用数据库账号密码 |
| EXAM_FIRST_TEACHER | 首次启动时填写第一个老师的用户名 |
| EXAM_FIRST_PASSWORD | 首次启动时填写该老师的密码，至少 8 个字符 |

也可以在 PowerShell 设置相同的环境变量，在 backend 目录执行 mvn.cmd spring-boot:run。首个老师建立成功后即可从运行配置中移除两个 EXAM_FIRST 变量。后端监听 127.0.0.1:8094。

## 启动前端

在 VS Code 打开 frontend 目录，在终端执行：

```powershell
npm.cmd ci
npm.cmd run dev
```

浏览器打开 http://127.0.0.1:5174。老师与学生共用登录入口，登录后显示对应页面。

## 验证业务流程

1. 选择老师身份登录，创建试卷，设置开放起止时间和答题时长，添加题目后发布，发布同时保存开放时间。每种题型都支持在题干框粘贴图片。发布后题目、分值和开放时间锁定。
2. 老师进入「老师注册码」，生成并分享一个 24 小时内有效的一次性注册码。另一位老师在注册页选择老师并填入此码。
3. 学生自助注册并登录，从已发布试卷开始考试。选择和文字作答都会保存到服务端，允许刷新后继续。个人截止时间取“开考时间＋答题时长”和“试卷开放截止时间”中较早者。
4. 单选题、多选题和填空题由系统按老师设置的答案判分。多选题须选中全部正确选项且无错选才得分。填空题每行可设置一个可接受答案，比较时忽略首尾空白、全角半角差异和字母大小写。含简答题的试卷在老师通过「成绩 → 批阅」提交后发布总分；纯客观题交卷后直接出分。到期由服务端按已保存的答案自动交卷。

页面和接口默认只监听本机。每位学生对每份试卷有一次答题机会。

## 当前电脑

MySQL 初始化完成后，可在 PowerShell 用 .\start-local.ps1 启动两个服务。已有 .local-exam.json 时，首次老师用户名和初始密码分别在 teacher 与 teacherPassword 字段；使用其他数据库密码时，可以通过环境变量 EXAM_DB_PASSWORD 覆盖文件中的值。该文件含本地凭据，已被 Git 忽略。首位老师创建成功后，可删除这两个老师字段。

当前电脑已在 IDEA 2019.3 中将 Project SDK 设为 JDK 17。打开 ExamApplication.java，点击 main 方法左侧绿色三角，再选择 Run ExamApplication。IDEA 后端会读取 backend/config/application.properties 中的本地数据库密码。使用 IDEA 启动后端时，在 frontend 目录单独运行 npm.cmd run dev 即可。若 8094 已被另一个考试后端占用，请先停止该实例。


设了截止时间的试卷到期后，截止前已有学生账号且从未开始答题的学生会标为缺考。两端成绩表均显示 0 分。截止后注册的学生不会被补记为过去考试的缺考。

学生可以在「个人资料」填写姓名并选择班级。老师创建新试卷时须勾选至少一个班级。考试截止前按学生当前班级开放，缺考按截止前的班级计算，已开始的考试与历史成绩会保留。此前未指定班级的试卷继续对所有学生开放。

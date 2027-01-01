# Third-Party Notices

commonbase 以 **Apache License 2.0** 发布（见根目录 `LICENSE`）。本文件汇总随发行物分发的第三方组件、
声明的许可证及许可证/NOTICE 位置，并列出 copyleft 组件的义务提示。本文件是工程合规信息汇总，不构成法律意见；
正式发布前应由法务复核。

生成方式：`python scripts/generate-third-party-notices.py --jar <fat jar> --licenses-csv <SCA licenses.csv>`。
组件版本与 jar 内嵌 LICENSE/NOTICE 文件来自实际构建的 fat jar；声明许可证优先取自 jar 内嵌 POM，
缺失时取自 SCA 清单（`licenses.csv`）。依赖升级后应重新生成本文件。

- 后端：当前构建的 Spring Boot fat jar（`commonbase-app`），包含 **103** 个 jar：**7** 个自有 commonbase 模块（`io.github.datagenplorix:*`，按项目 Apache-2.0 授权，版本随发布 tag）+ **96** 个第三方组件（下表列出）；
- 前端生产依赖：`web/package-lock.json` 中 **50** 个非 dev 包（仅用于构建 `web/dist` 的运行时依赖树）；
- 发行物中的 `LICENSE` 与本文件：后端镜像 `/app/licenses/`、前端镜像 `/usr/share/nginx/html/licenses/`，
  并打入 fat jar 的 `META-INF/`；嵌套的第三方 jar 保留其原始 `LICENSE`/`NOTICE` 文件。

## 1. 项目许可证

commonbase 自身代码按 Apache License, Version 2.0 授权，完整文本见根目录 `LICENSE`。
根 POM 与 `web/package.json` 均声明 `Apache-2.0`；镜像 OCI label 同样标注 Apache-2.0。

## 2. 后端 Maven 依赖

下表按实际 fat jar 的 `BOOT-INF/lib/` 列出第三方依赖（项目自有 `io.github.datagenplorix:*` 模块不列入，均按项目 Apache-2.0 授权）。
许可证文件与 NOTICE 文件路径均相对于各自 jar；未内嵌许可证文件的组件给出许可证链接。
第三方 jar 保留在 fat jar 的 `BOOT-INF/lib/` 内，其原始 LICENSE/NOTICE 未被修改。

| 组件（group:artifact:version） | 声明许可证 | 许可证文件 / 链接 | NOTICE 文件 |
|---|---|---|---|
| `ch.qos.logback:logback-classic:1.6.8` | EPL-2.0; LGPL-2.1-only | （未内嵌）; [EPL-2.0](https://www.eclipse.org/legal/epl-2.0/); [LGPL-2.1](https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html) | — |
| `ch.qos.logback:logback-core:1.6.8` | EPL-2.0; LGPL-2.1-only | （未内嵌）; [EPL-2.0](https://www.eclipse.org/legal/epl-2.0/); [LGPL-2.1](https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html) | — |
| `com.fasterxml:classmate:1.7.3` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `com.fasterxml.jackson.core:jackson-annotations:2.21` | The Apache Software License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `com.mysql:mysql-connector-j:26.10.0` | The GNU General Public License, v2 with Universal FOSS Exception, v1.0 | `LICENSE`; [GPL-2.0](https://www.gnu.org/licenses/old-licenses/gpl-2.0.html); [MySQL Universal FOSS Exception](https://oss.oracle.com/licenses/universal-foss-exception/) | — |
| `com.nimbusds:nimbus-jose-jwt:10.9.1` | The Apache Software License, Version 2.0; Apache License, Version 2.0; Apache-2.0 | （未内嵌）; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `com.sun.istack:istack-commons-runtime:4.1.2` | Eclipse Distribution License - v 1.0 | （未内嵌）; [EDL-1.0](https://www.eclipse.org/org/documents/edl-v10.php) | — |
| `com.zaxxer:HikariCP:7.0.2` | The Apache Software License, Version 2.0 | （未内嵌）; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `commons-logging:commons-logging:1.3.6` | Apache-2.0 | `META-INF/LICENSE.txt`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE.txt` |
| `io.micrometer:micrometer-commons:1.17.4` | The Apache Software License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `io.micrometer:micrometer-core:1.17.4` | The Apache Software License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `io.micrometer:micrometer-jakarta9:1.17.4` | The Apache Software License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `io.micrometer:micrometer-observation:1.17.4` | The Apache Software License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `jakarta.activation:jakarta.activation-api:2.1.4` | EDL 1.0 | `META-INF/LICENSE.md`; [EDL-1.0](https://www.eclipse.org/org/documents/edl-v10.php) | `META-INF/NOTICE.md` |
| `jakarta.annotation:jakarta.annotation-api:3.0.0` | EPL 2.0; GPL2 w/ CPE | `META-INF/LICENSE.md`; [EPL-2.0](https://www.eclipse.org/legal/epl-2.0/); [GPL-2.0](https://www.gnu.org/licenses/old-licenses/gpl-2.0.html); [GPL-2.0 with Classpath Exception](https://openjdk.org/legal/gplv2+ce.html) | `META-INF/NOTICE.md` |
| `jakarta.inject:jakarta.inject-api:2.0.1` | The Apache Software License, Version 2.0 | `META-INF/LICENSE.txt`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE.md` |
| `jakarta.persistence:jakarta.persistence-api:3.2.0` | Eclipse Public License v. 2.0; Eclipse Distribution License v. 1.0 | `META-INF/LICENSE.md`; [EPL-2.0](https://www.eclipse.org/legal/epl-2.0/); [EDL-1.0](https://www.eclipse.org/org/documents/edl-v10.php) | `META-INF/NOTICE.md` |
| `jakarta.transaction:jakarta.transaction-api:2.0.1` | EPL 2.0; GPL2 w/ CPE | `META-INF/LICENSE.md`; [EPL-2.0](https://www.eclipse.org/legal/epl-2.0/); [GPL-2.0](https://www.gnu.org/licenses/old-licenses/gpl-2.0.html); [GPL-2.0 with Classpath Exception](https://openjdk.org/legal/gplv2+ce.html) | `META-INF/NOTICE.md` |
| `jakarta.validation:jakarta.validation-api:3.1.1` | Apache License 2.0 | （未内嵌）; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `jakarta.xml.bind:jakarta.xml.bind-api:4.0.5` | Eclipse Distribution License - v 1.0 | `META-INF/LICENSE.md`; [EDL-1.0](https://www.eclipse.org/org/documents/edl-v10.php) | `META-INF/NOTICE.md` |
| `net.bytebuddy:byte-buddy:1.18.17` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.antlr:antlr4-runtime:4.13.2` | BSD-3-Clause | （未内嵌）; [BSD-3-Clause](https://opensource.org/license/bsd-3-clause) | — |
| `org.apache.logging.log4j:log4j-api:2.25.6` | Apache-2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.apache.logging.log4j:log4j-to-slf4j:2.25.6` | Apache-2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.apache.tomcat.embed:tomcat-embed-core:11.0.30` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.apache.tomcat.embed:tomcat-embed-el:11.0.30` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.apache.tomcat.embed:tomcat-embed-websocket:11.0.30` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.aspectj:aspectjweaver:1.9.27` | Eclipse Public License - v 2.0 | （未内嵌）; [EPL-2.0](https://www.eclipse.org/legal/epl-2.0/) | — |
| `org.checkerframework:checker-qual:3.55.1` | The MIT License | `META-INF/LICENSE.txt`; [MIT](https://opensource.org/license/mit) | — |
| `org.eclipse.angus:angus-activation:2.0.3` | EDL 1.0 | `META-INF/LICENSE.md`; [EDL-1.0](https://www.eclipse.org/org/documents/edl-v10.php) | `META-INF/NOTICE.md` |
| `org.flywaydb:flyway-core:12.4.0` | Apache License, Version 2.0 | `META-INF/LICENSE.txt`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `org.flywaydb:flyway-database-postgresql:12.4.0` | Apache License, Version 2.0 | （未内嵌）; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `org.glassfish.jaxb:jaxb-core:4.0.9` | Eclipse Distribution License - v 1.0 | `META-INF/LICENSE.md`; [EDL-1.0](https://www.eclipse.org/org/documents/edl-v10.php) | `META-INF/NOTICE.md` |
| `org.glassfish.jaxb:jaxb-runtime:4.0.9` | Eclipse Distribution License - v 1.0 | `META-INF/LICENSE.md`; [EDL-1.0](https://www.eclipse.org/org/documents/edl-v10.php) | `META-INF/NOTICE.md` |
| `org.glassfish.jaxb:txw2:4.0.9` | Eclipse Distribution License - v 1.0 | `META-INF/LICENSE.md`; [EDL-1.0](https://www.eclipse.org/org/documents/edl-v10.php) | `META-INF/NOTICE.md` |
| `org.hdrhistogram:HdrHistogram:2.2.2` | Public Domain, per Creative Commons CC0; BSD-2-Clause | `META-INF/LICENSE.txt`; [CC0-1.0](https://creativecommons.org/publicdomain/zero/1.0/); [BSD-2-Clause](https://opensource.org/license/bsd-2-clause) | — |
| `org.hibernate.models:hibernate-models:1.1.2` | Apache License Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `org.hibernate.orm:hibernate-core:7.4.18.Final` | Apache License, Version 2.0 | `META-INF/LICENSE.txt`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `org.hibernate.validator:hibernate-validator:9.1.6.Final` | Apache License 2.0 | `META-INF/license.txt`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `org.jboss.logging:jboss-logging:3.6.3.Final` | Apache License 2.0 | （未内嵌）; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `org.jspecify:jspecify:1.0.1` | The Apache License, Version 2.0 | （未内嵌）; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `org.postgresql:postgresql:42.7.15` | BSD-2-Clause | `META-INF/LICENSE`, `META-INF/licenses/com.ongres.scram/scram-client-3.2/META-INF/LICENSE`, `META-INF/licenses/com.ongres.scram/scram-common-3.2/META-INF/LICENSE`, `META-INF/licenses/com.ongres.stringprep/saslprep-2.2/META-INF/LICENSE`, `META-INF/licenses/com.ongres.stringprep/stringprep-2.2/META-INF/LICENSE`; [BSD-2-Clause](https://opensource.org/license/bsd-2-clause) | — |
| `org.quartz-scheduler:quartz:2.5.2` | The Apache License, Version 2.0 | （未内嵌）; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `org.slf4j:jul-to-slf4j:2.0.20` | MIT | `META-INF/LICENSE.txt`; [MIT](https://opensource.org/license/mit) | — |
| `org.slf4j:slf4j-api:2.0.20` | MIT | `META-INF/LICENSE.txt`; [MIT](https://opensource.org/license/mit) | — |
| `org.springframework:spring-aop:7.0.12` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework:spring-aspects:7.0.12` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework:spring-beans:7.0.12` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework:spring-context:7.0.12` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework:spring-context-support:7.0.12` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework:spring-core:7.0.12` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework:spring-expression:7.0.12` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework:spring-jdbc:7.0.12` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework:spring-orm:7.0.12` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework:spring-tx:7.0.12` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework:spring-web:7.0.12` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework:spring-webmvc:7.0.12` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-actuator:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-actuator-autoconfigure:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-autoconfigure:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-data-commons:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-data-jpa:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-flyway:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-health:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-hibernate:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-http-converter:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-jackson:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-jarmode-tools:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-jdbc:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-jpa:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-micrometer-metrics:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-micrometer-observation:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-persistence:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-quartz:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-security:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-security-oauth2-resource-server:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-servlet:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-sql:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-tomcat:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-transaction:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-validation:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-web-server:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.boot:spring-boot-webmvc:4.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `org.springframework.data:spring-data-commons:4.1.4` | Apache License, Version 2.0 | `META-INF/license.txt`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/notice.txt` |
| `org.springframework.data:spring-data-jpa:4.1.4` | Apache License, Version 2.0 | `META-INF/license.txt`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/notice.txt` |
| `org.springframework.security:spring-security-config:7.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE.txt`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `org.springframework.security:spring-security-core:7.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE.txt`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `org.springframework.security:spring-security-crypto:7.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE.txt`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `org.springframework.security:spring-security-oauth2-core:7.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE.txt`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `org.springframework.security:spring-security-oauth2-jose:7.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE.txt`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `org.springframework.security:spring-security-oauth2-resource-server:7.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE.txt`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `org.springframework.security:spring-security-web:7.1.4` | Apache License, Version 2.0 | `META-INF/LICENSE.txt`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `org.yaml:snakeyaml:2.6` | Apache License, Version 2.0 | （未内嵌）; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | — |
| `tools.jackson.core:jackson-core:3.1.10` | The Apache Software License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |
| `tools.jackson.core:jackson-databind:3.1.10` | The Apache Software License, Version 2.0 | `META-INF/LICENSE`; [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | `META-INF/NOTICE` |

## 3. Copyleft 组件与义务说明

以下组件声明的许可证包含 EPL/LGPL/GPL（或 GPL + Classpath/FOSS 例外）条款。所有组件均以未修改的上游 jar 形式分发。

### ch.qos.logback:logback-classic:1.6.8

- 声明许可证：EPL-2.0; LGPL-2.1-only
- 许可证链接：[EPL-2.0](https://www.eclipse.org/legal/epl-2.0/); [LGPL-2.1](https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html)
- jar 内许可证/NOTICE：（jar 内未内嵌许可证文件，见链接）; —
- 义务说明：Logback 采用 **EPL-2.0 或 LGPL-2.1-only 双许可**（可按其一使用）。以未修改的 jar 形式随应用分发：保留许可证与声明，随附 EPL-2.0/LGPL-2.1 文本或链接；若分发修改后的 Logback 源码，须按所选许可提供修改后的源码；LGPL-2.1 还要求允许用户替换/重新链接该库。 上游源码：https://github.com/qos-ch/logback。

### ch.qos.logback:logback-core:1.6.8

- 声明许可证：EPL-2.0; LGPL-2.1-only
- 许可证链接：[EPL-2.0](https://www.eclipse.org/legal/epl-2.0/); [LGPL-2.1](https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html)
- jar 内许可证/NOTICE：（jar 内未内嵌许可证文件，见链接）; —
- 义务说明：Logback 采用 **EPL-2.0 或 LGPL-2.1-only 双许可**（可按其一使用）。以未修改的 jar 形式随应用分发：保留许可证与声明，随附 EPL-2.0/LGPL-2.1 文本或链接；若分发修改后的 Logback 源码，须按所选许可提供修改后的源码；LGPL-2.1 还要求允许用户替换/重新链接该库。 上游源码：https://github.com/qos-ch/logback。

### com.mysql:mysql-connector-j:26.10.0

- 声明许可证：The GNU General Public License, v2 with Universal FOSS Exception, v1.0
- 许可证链接：[GPL-2.0](https://www.gnu.org/licenses/old-licenses/gpl-2.0.html); [MySQL Universal FOSS Exception](https://oss.oracle.com/licenses/universal-foss-exception/)
- jar 内许可证/NOTICE：`LICENSE`; —
- 义务说明：MySQL Connector/J 采用 **GPL-2.0 + Universal FOSS Exception v1.0**。jar 内已附带完整 `LICENSE`；本项目以未修改的库形式随 Apache-2.0 应用分发，并按 FOSS Exception 使用。如修改 Connector/J 或在例外范围之外再分发，应重新评估 GPL-2.0 义务（提供对应源码/许可文本）。 上游源码：https://github.com/mysql/mysql-connector-j。

### jakarta.annotation:jakarta.annotation-api:3.0.0

- 声明许可证：EPL 2.0; GPL2 w/ CPE
- 许可证链接：[EPL-2.0](https://www.eclipse.org/legal/epl-2.0/); [GPL-2.0](https://www.gnu.org/licenses/old-licenses/gpl-2.0.html); [GPL-2.0 with Classpath Exception](https://openjdk.org/legal/gplv2+ce.html)
- jar 内许可证/NOTICE：`META-INF/LICENSE.md`; `META-INF/NOTICE.md`
- 义务说明：Jakarta API 采用 **EPL-2.0 或 GPL-2.0 with Classpath Exception 双许可**；jar 内附 `META-INF/LICENSE.md` 与 `META-INF/NOTICE.md`。保留许可与 NOTICE；若分发修改后的源码，按所选许可履行源码提供义务。 上游源码：https://github.com/jakartaee/common-annotations-api。

### jakarta.persistence:jakarta.persistence-api:3.2.0

- 声明许可证：Eclipse Public License v. 2.0; Eclipse Distribution License v. 1.0
- 许可证链接：[EPL-2.0](https://www.eclipse.org/legal/epl-2.0/); [EDL-1.0](https://www.eclipse.org/org/documents/edl-v10.php)
- jar 内许可证/NOTICE：`META-INF/LICENSE.md`; `META-INF/NOTICE.md`
- 义务说明：采用 **EDL-1.0 或 EPL-2.0 双许可**；jar 内附 `META-INF/LICENSE.md` 与 `META-INF/NOTICE.md`。保留许可/NOTICE；如选择 EPL-2.0 并分发修改后的源码，须履行 EPL 的源码提供义务。 上游源码：https://github.com/jakartaee/persistence。

### jakarta.transaction:jakarta.transaction-api:2.0.1

- 声明许可证：EPL 2.0; GPL2 w/ CPE
- 许可证链接：[EPL-2.0](https://www.eclipse.org/legal/epl-2.0/); [GPL-2.0](https://www.gnu.org/licenses/old-licenses/gpl-2.0.html); [GPL-2.0 with Classpath Exception](https://openjdk.org/legal/gplv2+ce.html)
- jar 内许可证/NOTICE：`META-INF/LICENSE.md`; `META-INF/NOTICE.md`
- 义务说明：Jakarta API 采用 **EPL-2.0 或 GPL-2.0 with Classpath Exception 双许可**；jar 内附 `META-INF/LICENSE.md` 与 `META-INF/NOTICE.md`。保留许可与 NOTICE；若分发修改后的源码，按所选许可履行源码提供义务。 上游源码：https://github.com/jakartaee/transactions。

### org.aspectj:aspectjweaver:1.9.27

- 声明许可证：Eclipse Public License - v 2.0
- 许可证链接：[EPL-2.0](https://www.eclipse.org/legal/epl-2.0/)
- jar 内许可证/NOTICE：（jar 内未内嵌许可证文件，见链接）; —
- 义务说明：采用 **EPL-2.0**。保留许可证与声明；如分发修改后的源码，须按 EPL-2.0 提供修改后的源码。 上游源码：https://github.com/eclipse-aspectj/aspectj。

### 通用说明

- **EPL-2.0**：允许商业/开源使用与再分发；若分发修改后的 EPL 源码，须按 EPL-2.0 提供修改后的源码；保留版权、许可与 NOTICE。
- **LGPL-2.1-only**（Logback 双许可之一）：分发未修改库时保留许可与声明；分发修改后的库须提供修改后的源码；结合作品须允许用户替换/重新链接该库。Logback 同时可按 EPL-2.0 使用，发行方可在二者中择一。
- **GPL-2.0 + Universal FOSS Exception v1.0**（MySQL Connector/J）：例外允许符合条件的自由/开源项目在例外范围内使用；本项目按 Apache-2.0 发布，jar 内附完整 `LICENSE`。如修改 Connector/J 或在例外之外再分发，需按 GPL-2.0 履行相应义务。
- **GPL-2.0 with Classpath Exception**（Jakarta API 双许可之一）：可与独立模块链接并按其自身许可分发；若修改受 GPL+CPE 约束的源码并分发，需遵守 GPL+CPE 的源码提供等义务；也可选择 EPL-2.0。
- **EDL-1.0** 是 BSD 风格宽松许可（不是 copyleft），仅需保留版权与许可声明；与 EPL 双许可的组件可择一使用。
- 本项目的 Apache-2.0 许可不改变第三方组件各自许可证的适用；本文件提供的链接/路径仅便于获取对应文本。

## 4. 前端生产 npm 依赖

来自 `web/package-lock.json` 中非 dev 的运行时包（含传递依赖）；devDependencies（Vite、TypeScript、测试/E2E 工具等）不进入生产 `web/dist`，未列入。

| 包 | 版本 | 声明许可证 | 许可证链接 |
|---|---|---|---|
| `@babel/helper-string-parser` | 7.29.20 | MIT | [MIT](https://opensource.org/license/mit) |
| `@babel/helper-validator-identifier` | 7.29.20 | MIT | [MIT](https://opensource.org/license/mit) |
| `@babel/parser` | 7.29.21 | MIT | [MIT](https://opensource.org/license/mit) |
| `@babel/types` | 7.29.20 | MIT | [MIT](https://opensource.org/license/mit) |
| `@ctrl/tinycolor` | 4.3.3 | MIT | [MIT](https://opensource.org/license/mit) |
| `@element-plus/icons-vue` | 2.3.2 | MIT | [MIT](https://opensource.org/license/mit) |
| `@floating-ui/core` | 1.8.1 | MIT | [MIT](https://opensource.org/license/mit) |
| `@floating-ui/dom` | 1.8.1 | MIT | [MIT](https://opensource.org/license/mit) |
| `@floating-ui/utils` | 0.2.13 | MIT | [MIT](https://opensource.org/license/mit) |
| `@jridgewell/sourcemap-codec` | 1.6.0 | MIT | [MIT](https://opensource.org/license/mit) |
| `@popperjs/core` | 2.11.8 | MIT | [MIT](https://opensource.org/license/mit) |
| `@types/lodash` | 4.17.28 | MIT | [MIT](https://opensource.org/license/mit) |
| `@types/lodash-es` | 4.17.12 | MIT | [MIT](https://opensource.org/license/mit) |
| `@types/web-bluetooth` | 0.0.21 | MIT | [MIT](https://opensource.org/license/mit) |
| `@vue/compiler-core` | 3.5.48 | MIT | [MIT](https://opensource.org/license/mit) |
| `@vue/compiler-dom` | 3.5.48 | MIT | [MIT](https://opensource.org/license/mit) |
| `@vue/compiler-sfc` | 3.5.48 | MIT | [MIT](https://opensource.org/license/mit) |
| `@vue/compiler-ssr` | 3.5.48 | MIT | [MIT](https://opensource.org/license/mit) |
| `@vue/devtools-api` | 6.6.4 | MIT | [MIT](https://opensource.org/license/mit) |
| `@vue/reactivity` | 3.5.48 | MIT | [MIT](https://opensource.org/license/mit) |
| `@vue/runtime-core` | 3.5.48 | MIT | [MIT](https://opensource.org/license/mit) |
| `@vue/runtime-dom` | 3.5.48 | MIT | [MIT](https://opensource.org/license/mit) |
| `@vue/server-renderer` | 3.5.48 | MIT | [MIT](https://opensource.org/license/mit) |
| `@vue/shared` | 3.5.48 | MIT | [MIT](https://opensource.org/license/mit) |
| `@vueuse/core` | 15.0.0 | MIT | [MIT](https://opensource.org/license/mit) |
| `@vueuse/metadata` | 15.0.0 | MIT | [MIT](https://opensource.org/license/mit) |
| `@vueuse/shared` | 15.0.0 | MIT | [MIT](https://opensource.org/license/mit) |
| `async-validator` | 4.2.5 | MIT | [MIT](https://opensource.org/license/mit) |
| `csstype` | 3.2.4 | MIT | [MIT](https://opensource.org/license/mit) |
| `dayjs` | 1.11.23 | MIT | [MIT](https://opensource.org/license/mit) |
| `echarts` | 6.1.0 | Apache-2.0 | [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) |
| `element-plus` | 2.14.10 | MIT | [MIT](https://opensource.org/license/mit) |
| `entities` | 7.0.1 | BSD-2-Clause | [BSD-2-Clause](https://opensource.org/license/bsd-2-clause) |
| `estree-walker` | 2.0.2 | MIT | [MIT](https://opensource.org/license/mit) |
| `lodash` | 4.18.1 | MIT | [MIT](https://opensource.org/license/mit) |
| `lodash-es` | 4.18.1 | MIT | [MIT](https://opensource.org/license/mit) |
| `lodash-unified` | 1.0.3 | MIT | [MIT](https://opensource.org/license/mit) |
| `magic-string` | 0.30.21 | MIT | [MIT](https://opensource.org/license/mit) |
| `memoize-one` | 6.0.0 | MIT | [MIT](https://opensource.org/license/mit) |
| `nanoid` | 3.3.20 | MIT | [MIT](https://opensource.org/license/mit) |
| `normalize-wheel-es` | 1.2.0 | BSD-3-Clause | [BSD-3-Clause](https://opensource.org/license/bsd-3-clause) |
| `picocolors` | 1.1.1 | ISC | [ISC](https://opensource.org/license/isc-license-txt) |
| `postcss` | 8.5.35 | MIT | [MIT](https://opensource.org/license/mit) |
| `source-map-js` | 1.3.0 | BSD-3-Clause | [BSD-3-Clause](https://opensource.org/license/bsd-3-clause) |
| `tslib` | 2.3.0 | 0BSD | [0BSD](https://opensource.org/license/0bsd) |
| `typescript` | 5.9.3 | Apache-2.0 | [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) |
| `vue` | 3.5.48 | MIT | [MIT](https://opensource.org/license/mit) |
| `vue-component-type-helpers` | 3.4.5 | MIT | [MIT](https://opensource.org/license/mit) |
| `vue-router` | 4.6.5 | MIT | [MIT](https://opensource.org/license/mit) |
| `zrender` | 6.1.0 | BSD-3-Clause | [BSD-3-Clause](https://opensource.org/license/bsd-3-clause) |

## 5. 容器基础镜像与操作系统包

- **web**：`nginxinc/nginx-unprivileged:1.31.7-alpine@sha256:b5047b9b76845eac124358373c6852377c52e4b05834a47647e955dd91cb8f1e`
  （nginx 1.31.7，Alpine 3.24；构建时执行 `apk upgrade --no-cache` 应用当前 Alpine 3.24 安全修复）。nginx 与 Alpine 基础系统包按各自上游许可证分发；`apk info` 可查看已安装包及其声明许可证。
- **backend**：`eclipse-temurin:21-jre-jammy@sha256:c49679030e6d840bd2ec87f6f0fe4bef44f788db4b80128c2b09f71563aa1a7f`（Ubuntu 22.04 + Temurin JRE 21；系统包按各自上游许可证分发，许可证文本位于 `/usr/share/doc/`）。
- 基础镜像/OS 包不在上面的 Maven/npm 清单中；如发布政策要求完整 OS SBOM/许可证清单，应另行生成镜像 SBOM 并随发布归档。

## 6. NOTICE 与保留

- 根 `LICENSE` 与本文件随两个发行镜像一同提供；fat jar 根目录 `META-INF/` 中也有副本。
- 各第三方 jar 的原始 `LICENSE`/`NOTICE`/`COPYING` 文件保留在 fat jar 的 `BOOT-INF/lib/<jar>` 内；
  含 NOTICE 的组件已在上表列出 NOTICE 路径。修改或重新打包嵌套 jar 时不得删除这些文件。
- 本文件不含任何组件的完整许可证正文；EPL-2.0/LGPL-2.1/GPL-2.0 等许可证文本可通过上表链接获取；
  MySQL Connector/J、Jakarta API 等已在其 jar 内附带完整许可证文本。
- 本文件应在依赖或基础镜像变化后重新生成并复核；它不是法律意见，也不替代针对发布地区的法律审查。

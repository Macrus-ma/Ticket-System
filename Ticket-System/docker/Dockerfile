FROM eclipse-temurin:21-jre

# 构建上下文是各服务模块目录，jar 由本地 `mvn package` 预先生成
ARG JAR_FILE=target/*.jar

WORKDIR /app
COPY ${JAR_FILE} app.jar

ENV TZ=Asia/Shanghai \
    JAVA_OPTS="-XX:MaxRAMPercentage=70 -XX:+UseG1GC -Djava.security.egd=file:/dev/./urandom"

EXPOSE 8080

ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar /app/app.jar"]

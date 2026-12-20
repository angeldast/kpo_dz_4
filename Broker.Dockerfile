# syntax=docker/dockerfile:1
FROM eclipse-temurin:21-jre
WORKDIR /opt/broker
ADD --checksum=sha256:f1bd27a345d434ec3753650b5ad356f51ec30165ed01a8ef8749c6b9391535f3 https://repo.maven.apache.org/maven2/org/apache/activemq/apache-activemq/6.1.4/apache-activemq-6.1.4-bin.tar.gz /tmp/broker.tar.gz
RUN tar xzf /tmp/broker.tar.gz --strip-components=1 && rm /tmp/broker.tar.gz
CMD ["bin/activemq", "console"]

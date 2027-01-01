FROM maven:3.9-eclipse-temurin-21

ARG NODE_VERSION=24.16.0

RUN curl -fsSL "https://nodejs.org/dist/v${NODE_VERSION}/node-v${NODE_VERSION}-linux-x64.tar.gz" -o /tmp/node.tar.gz \
    && tar -xzf /tmp/node.tar.gz -C /opt \
    && mv "/opt/node-v${NODE_VERSION}-linux-x64" /opt/node \
    && ln -sf /opt/node/bin/node /usr/local/bin/node \
    && ln -sf /opt/node/bin/npm /usr/local/bin/npm \
    && ln -sf /opt/node/bin/npx /usr/local/bin/npx \
    && rm /tmp/node.tar.gz \
    && node --version \
    && npm --version

RUN ln -sf /opt/node/bin/corepack /usr/local/bin/corepack \
    && corepack --version

FROM eclipse-temurin:25-jdk

WORKDIR /app
COPY src/ src/
RUN find src -name '*.java' -print0 | xargs -0 javac --release 25 -d classes

ENTRYPOINT ["java", "-cp", "/app/classes", "lab.Main"]
CMD ["--source-crash", "3", "--out", "/results"]

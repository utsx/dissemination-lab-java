FROM eclipse-temurin:25-jdk

WORKDIR /app
COPY src/ src/
RUN javac --release 25 -d classes src/lab/*.java

ENTRYPOINT ["java", "-cp", "/app/classes", "lab.Main"]
CMD ["--source-crash", "3", "--out", "/results"]

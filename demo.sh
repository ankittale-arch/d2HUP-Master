#!/bin/sh
# Builds the project and starts the local web demo: ./demo.sh [port]
set -e
cd "$(dirname "$0")"
mvn -q compile
exec java -cp target/classes com.dissertation.d2hup.demo.DemoServer "$@"

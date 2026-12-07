#!/bin/sh
set -eu

readiness=$(curl --silent --output /dev/null --write-out '%{http_code}' \
  --connect-timeout 1 --max-time 3 http://127.0.0.1:8081/actuator/health/readiness)
[ "$readiness" = 200 ]
api=$(curl --silent --output /dev/null --write-out '%{http_code}' \
  --connect-timeout 1 --max-time 2 http://127.0.0.1:8080/api/v1/triage/events)
[ "$api" = 401 ]

set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true ]]
export AWS_ACCESS_KEY_ID=localexercise AWS_SECRET_ACCESS_KEY=$(openssl rand -hex 24)
export AWS_DEFAULT_REGION=us-east-1 AWS_EC2_METADATA_DISABLED=true
export TEST_S3=http://127.0.0.1:9000
docker run -d --rm --name exercise-storage -p 127.0.0.1:9000:9000 \
  -e MINIO_ROOT_USER="$AWS_ACCESS_KEY_ID" -e MINIO_ROOT_PASSWORD="$AWS_SECRET_ACCESS_KEY" \
  chainguard/minio@sha256:474964d16792c39330e2c0abbf52ed515c3e4ac0fcdec977705ee1eae4e63e60 server /tmp/exercise
trap 'docker stop exercise-storage' EXIT
curl --retry 15 --retry-connrefused --retry-delay 2 -fsS "$TEST_S3/minio/health/ready"
aws --endpoint-url "$TEST_S3" s3api create-bucket --bucket docket-private
export DOCKET_ACCESS=$AWS_ACCESS_KEY_ID DOCKET_SECRET=$AWS_SECRET_ACCESS_KEY
export TEST_SCANNER="$RUNNER_TEMP/scan"
printf 'DocketExercise:0:*:444f434b45545f5343414e5f544553545f4d41524b4552\n' >"$RUNNER_TEMP/test.ndb"
printf '#!/bin/sh\nexec /usr/bin/clamscan -d "%s/test.ndb" "$@"\n' "$RUNNER_TEMP" >"$TEST_SCANNER"
chmod +x "$TEST_SCANNER"
./mvnw -B -Dtest=FilingTest#storageBoundary test

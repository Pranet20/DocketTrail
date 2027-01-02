set -euo pipefail
image=${1:?supply an immutable image}
[[ $image =~ ^[a-z0-9./:_-]+@sha256:[a-f0-9]{64}$ ]]
k() { kubectl --context "${LAB_CONTEXT:?}" -n docket-lab "$@"; }
previous=$(k get deployment core -o jsonpath='{.spec.template.spec.containers[0].image}')
[[ $previous =~ @sha256:[a-f0-9]{64}$ ]]
probe() {
  k rollout status deployment/"$1" --timeout=180s &&
  k get --raw "/api/v1/namespaces/docket-lab/services/http:$1:8080/proxy/v1/system/ready" >/dev/null
}
k set image deployment/canary core="$image"
probe canary
k set image deployment/core core="$image"
if ! probe core; then
  k set image deployment/core core="$previous"
  probe core
  exit 1
fi

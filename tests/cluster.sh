set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true ]]
export KUBECONFIG="$RUNNER_TEMP/lab-kubeconfig"
kind create cluster --name docket --wait 120s --kubeconfig "$KUBECONFIG"
trap 'kind delete cluster --name docket' EXIT
docker tag "$(docker compose images -q core)" docket-core:lab
kind load docker-image docket-core:lab --name docket
db=$(docker compose ps -q db)
docker network connect kind "$db"
ip=$(docker inspect -f '{{.NetworkSettings.Networks.kind.IPAddress}}' "$db")
kubectl create namespace docket-lab
k() { kubectl -n docket-lab "$@"; }
k create secret generic docket-core --from-literal=DOCKET_URL="jdbc:postgresql://$ip:5432/docket_restore" \
  --from-literal=DOCKET_MIGRATOR=postgres --from-literal=DOCKET_MIGRATOR_PASSWORD="$MIGRATOR_PASSWORD" \
  --from-literal=DOCKET_PASSWORD="$APP_PASSWORD"
k apply -f infra/k8s/core.yaml
k rollout status deployment/core --timeout=240s
k delete hpa core
k patch service core -p '{"spec":{"type":"NodePort","sessionAffinity":"None","ports":[{"name":"http","port":8080,"targetPort":8080,"nodePort":30080}]}}'
for target in 1 2 3 2; do
  k scale deployment/core --replicas="$target"
  k rollout status deployment/core --timeout=180s
  k get deployment core
  if [[ $target -lt 3 ]]; then
    echo "k6 replicas=$target"
    docker run --rm -i --network kind grafana/k6:0.54.0 run --quiet - <tests/load.js
  fi
  [[ $(k get deployment core -o jsonpath='{.status.readyReplicas}') == "$target" ]]
  for i in {1..10}; do
    k get --raw /api/v1/namespaces/docket-lab/services/http:core:http/proxy/v1/system/status | grep -q SIMULATION
  done
done

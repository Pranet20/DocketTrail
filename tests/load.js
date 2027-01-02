import http from 'k6/http';
import { check, sleep } from 'k6';

export const options = {
  vus: 4, iterations: 400, noConnectionReuse: true,
  thresholds: { checks: ['rate==1'], http_req_duration: ['p(95)<1000'] },
};

export default function () {
  const ready = __ITER % 2 === 0;
  const response = http.get('http://docket-control-plane:30080/v1/system/' + (ready ? 'ready' : 'status'));
  check(response, { 'expected response': r => ready ? r.status === 204 :
    r.status === 200 && r.json('mode') === 'SIMULATION' });
  sleep(0.04);
}

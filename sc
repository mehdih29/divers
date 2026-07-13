curl -s localhost:9600/_node/stats/pipelines \
| jq '.pipelines | to_entries[] | {
  pipeline: .key,
  workers: .value.pipeline.workers,
  events_in: .value.events.in,
  events_out: .value.events.out,
  duration_ms: .value.events.duration_in_millis,
  queue_push_ms: .value.events.queue_push_duration_in_millis,
  worker_utilization: .value.flow.worker_utilization.current,
  queue_backpressure: .value.flow.queue_backpressure.current,
  queue_type: .value.queue.type,
  queue_size_bytes: .value.queue.queue_size_in_bytes
}'



[Unit]
Description=Filebeat
Documentation=https://www.elastic.co/beats/filebeat
Wants=network-online.target
After=network-online.target

[Service]
Type=simple
User=filebeat
Group=filebeat
WorkingDirectory=/XYZ/filebeat-8.6.0-linux-x86_64

ExecStart=/XYZ/filebeat-8.6.0-linux-x86_64/filebeat \
  -c /XYZ/filebeat-8.6.0-linux-x86_64/filebeat.yml \
  --path.home /XYZ/filebeat-8.6.0-linux-x86_64 \
  --path.config /XYZ/filebeat-8.6.0-linux-x86_64 \
  --path.data /XYZ/filebeat-8.6.0-linux-x86_64/data \
  --path.logs /XYZ/filebeat-8.6.0-linux-x86_64/logs

Restart=always
RestartSec=5

LimitNOFILE=65536

[Install]
WantedBy=multi-user.target

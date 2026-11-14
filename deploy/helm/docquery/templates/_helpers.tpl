{{/* Resource name prefix: the release name (one DocQuery per release). */}}
{{- define "docquery.name" -}}
{{- .Release.Name | trunc 40 | trimSuffix "-" -}}
{{- end -}}

{{- define "docquery.labels" -}}
app.kubernetes.io/part-of: docquery
app.kubernetes.io/instance: {{ .Release.Name }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
helm.sh/chart: {{ .Chart.Name }}-{{ .Chart.Version }}
{{- end -}}

{{/* Selector labels of one component: include "docquery.selector" (list . "api-service") */}}
{{- define "docquery.selector" -}}
app.kubernetes.io/instance: {{ (index . 0).Release.Name }}
app.kubernetes.io/name: {{ index . 1 }}
{{- end -}}

{{- define "docquery.image" -}}
{{- $root := index . 0 -}}
{{- printf "%s/%s:%s" $root.Values.image.registry (index . 1) $root.Values.image.tag -}}
{{- end -}}

{{- define "docquery.secretName" -}}
{{- default (printf "%s-secrets" (include "docquery.name" .)) .Values.secrets.existingSecret -}}
{{- end -}}

{{- define "docquery.postgresHost" -}}
{{- if .Values.postgres.enabled -}}{{ include "docquery.name" . }}-postgres{{- else -}}{{ required "postgres.external.host is required when postgres.enabled=false" .Values.postgres.external.host }}{{- end -}}
{{- end -}}

{{- define "docquery.postgresPort" -}}
{{- if .Values.postgres.enabled -}}5432{{- else -}}{{ .Values.postgres.external.port }}{{- end -}}
{{- end -}}

{{- define "docquery.kafkaBootstrap" -}}
{{- if .Values.kafka.enabled -}}{{ include "docquery.name" . }}-kafka:29092{{- else -}}{{ required "kafka.external.bootstrapServers is required when kafka.enabled=false" .Values.kafka.external.bootstrapServers }}{{- end -}}
{{- end -}}

{{- define "docquery.s3Endpoint" -}}
{{- if .Values.objectStorage.enabled -}}http://{{ include "docquery.name" . }}-object-storage:8333{{- else -}}{{ .Values.objectStorage.external.endpoint }}{{- end -}}
{{- end -}}

{{- define "docquery.issuerUri" -}}
{{- if .Values.keycloak.enabled -}}{{ .Values.publicUrl }}/keycloak/realms/docquery{{- else -}}{{ required "keycloak.external.issuerUri is required when keycloak.enabled=false" .Values.keycloak.external.issuerUri }}{{- end -}}
{{- end -}}

{{- define "docquery.jwkSetUri" -}}
{{- if .Values.keycloak.enabled -}}http://{{ include "docquery.name" . }}-keycloak:8080/keycloak/realms/docquery/protocol/openid-connect/certs{{- else -}}{{ required "keycloak.external.jwkSetUri is required when keycloak.enabled=false" .Values.keycloak.external.jwkSetUri }}{{- end -}}
{{- end -}}

{{- define "docquery.ollamaUrl" -}}
{{- if .Values.ollama.enabled -}}http://{{ include "docquery.name" . }}-ollama:11434{{- else -}}{{ required "ollama.external.baseUrl is required when ollama.enabled=false" .Values.ollama.external.baseUrl }}{{- end -}}
{{- end -}}

{{/* Settings both Spring services read from the shared ConfigMap and Secret. */}}
{{- define "docquery.commonEnv" -}}
- name: DB_URL
  value: jdbc:postgresql://{{ include "docquery.postgresHost" . }}:{{ include "docquery.postgresPort" . }}/{{ .Values.postgres.database }}
- name: DB_USERNAME
  value: {{ .Values.postgres.username | quote }}
- name: DB_PASSWORD
  valueFrom: { secretKeyRef: { name: {{ include "docquery.secretName" . }}, key: postgres-password } }
- name: S3_SECRET_KEY
  valueFrom: { secretKeyRef: { name: {{ include "docquery.secretName" . }}, key: s3-secret-key } }
{{- end -}}

{{/*
Waits until host:port accepts TCP connections before the main container starts, so pods start in order
instead of crash-looping: include "docquery.waitFor" (list . "postgres" "host" "5432"). Uses bash's
/dev/tcp from the api-service image (no extra image to pull).
*/}}
{{- define "docquery.waitFor" -}}
- name: wait-for-{{ index . 1 }}
  image: {{ include "docquery.image" (list (index . 0) "api-service") }}
  imagePullPolicy: {{ (index . 0).Values.image.pullPolicy }}
  command: ["bash", "-c", "until (exec 3<>/dev/tcp/{{ index . 2 }}/{{ index . 3 }}) 2>/dev/null; do echo 'waiting for {{ index . 1 }}'; sleep 2; done"]
  securityContext:
    # Numeric, so runAsNonRoot can be verified in any pod (Keycloak's pod sets no runAsUser).
    runAsNonRoot: true
    runAsUser: 10001
    runAsGroup: 10001
    {{- toYaml (index . 0).Values.containerSecurityContext | nindent 4 }}
  resources:
    requests: { cpu: 10m, memory: 16Mi }
    limits: { memory: 64Mi }
{{- end -}}

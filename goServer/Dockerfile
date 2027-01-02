FROM golang:1.27-alpine AS build
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY . .
RUN CGO_ENABLED=0 go test ./... && CGO_ENABLED=0 go build -o /wms-gateway .

FROM alpine:3.25
COPY --from=build /wms-gateway /wms-gateway
USER nobody
EXPOSE 9090 7001
ENTRYPOINT ["/wms-gateway"]

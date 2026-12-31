FROM golang:1.26-alpine AS build
WORKDIR /src
COPY go.mod *.go ./
RUN go vet ./... && go test ./... && CGO_ENABLED=0 go build -buildvcs=false -o /bench .

FROM alpine:3.22
COPY --from=build /bench /usr/local/bin/bench
ENTRYPOINT ["bench"]

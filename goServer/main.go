package main

import (
	"context"
	"encoding/json"
	"encoding/xml"
	"fmt"
	"log"
	"net"

	pb "transformation/proto"

	"google.golang.org/grpc"
)

type server struct {
	pb.UnimplementedTransformationServiceServer
}

func (s *server) Convert(ctx context.Context, in *pb.TransformRequest) (*pb.TransformResponse, error) {
	log.Printf("Received: %v", in)

	switch in.GetConversionType() {
	case pb.ConversionType_XML_TO_JSON:
		var xmlData map[string]interface{}
		if err := xml.Unmarshal(in.GetData(), &xmlData); err != nil {
			return nil, fmt.Errorf("failed to unmarshal XML: %v", err)
		}
		jsonBytes, err := json.Marshal(xmlData)
		if err != nil {
			return nil, fmt.Errorf("failed to marshal JSON: %v", err)
		}
		log.Printf("Converted XML to JSON: %s", string(jsonBytes))
		return &pb.TransformResponse{
			Payload: &pb.TransformResponse_JsonResult{
				JsonResult: string(jsonBytes),
			},
		}, nil

	case pb.ConversionType_JSON_TO_XML:
		var data map[string]interface{}
		err := json.Unmarshal([]byte(in.GetJsonPayload()), &data)
		if err != nil {
			return nil, fmt.Errorf("failed to unmarshal JSON: %v", err)
		}
		xmlBytes, err := xml.Marshal(data)
		if err != nil {
			return nil, fmt.Errorf("failed to marshal XML: %v", err)
		}
		log.Printf("Converted JSON to XML: %s", string(xmlBytes))
		return &pb.TransformResponse{
			Payload: &pb.TransformResponse_XmlResult{
				XmlResult: string(xmlBytes),
			},
		}, nil

	case pb.ConversionType_BYTES_TO_JSON:
		jsonString := string(in.GetBytePayload())
		log.Printf("Converted BYTES to JSON: %s", jsonString)
		return &pb.TransformResponse{
			Payload: &pb.TransformResponse_JsonResult{
				JsonResult: jsonString,
			},
		}, nil

	case pb.ConversionType_JSON_TO_BYTES:
		byteData := []byte(in.GetJsonPayload())
		log.Printf("Converted JSON to BYTES: %s", string(byteData))
		return &pb.TransformResponse{
			Payload: &pb.TransformResponse_ByteResult{
				ByteResult: byteData,
			},
		}, nil

	default:
		return nil, fmt.Errorf("unsupported conversion type: %v", in.GetConversionType())
	}
}

func main() {
	// Use port 9090
	lis, err := net.Listen("tcp", ":9090")
	if err != nil {
		log.Fatalf("failed to listen: %v", err)
	}
	defer lis.Close()

	s := grpc.NewServer()
	defer s.Stop()

	pb.RegisterTransformationServiceServer(s, &server{})
	log.Printf("Server is running on port 9090")

	// Start listening for incoming requests
	if err := s.Serve(lis); err != nil {
		log.Fatalf("failed to serve: %v", err)
	}
	log.Println("Server stopped")
}

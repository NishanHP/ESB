import com.google.protobuf.gradle.id

plugins {
	java
	id("org.springframework.boot") version "3.3.5"
	id("io.spring.dependency-management") version "1.1.7"
	id("com.google.protobuf") version "0.9.4"
}

group = "com.swiftlogic"
version = "0.0.1-SNAPSHOT"

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(21)
	}
}

configurations {
	compileOnly {
		extendsFrom(configurations.annotationProcessor.get())
	}
}

repositories {
	mavenCentral()
}

// Apply dependency management first
dependencyManagement {
	imports {
		mavenBom("org.springframework.boot:spring-boot-dependencies:3.3.5")
		mavenBom("org.springframework.cloud:spring-cloud-dependencies:2023.0.3")
	}
}

// Generates Java classes from the CMS schema
val xjc: Configuration by configurations.creating

dependencies {
	// Service login at Keycloak - version managed by BOM
	implementation("org.springframework.boot:spring-boot-starter-oauth2-client")

	// SOAP client for the CMS - versions managed by BOM
	implementation("org.springframework.boot:spring-boot-starter-web-services")
	runtimeOnly("org.glassfish.jaxb:jaxb-runtime")
	xjc("org.glassfish.jaxb:jaxb-xjc")
	testImplementation("org.springframework.ws:spring-ws-test")

	// Spring Boot starters - versions managed by BOM
	implementation("org.springframework.boot:spring-boot-starter-integration")
	implementation("org.springframework.boot:spring-boot-starter-security")
	implementation("org.springframework.boot:spring-boot-starter-web")

	// Spring Integration - versions managed by BOM
	implementation("org.springframework.integration:spring-integration-http")
	implementation("org.springframework.integration:spring-integration-kafka")
	implementation("org.springframework.integration:spring-integration-ip")

	// Kafka - version managed by BOM
	implementation("org.springframework.kafka:spring-kafka")

	// Security - version managed by BOM
	implementation("org.springframework.security:spring-security-messaging")

	// Cloud - version managed by BOM
	implementation("org.springframework.cloud:spring-cloud-starter-openfeign")

	// gRPC and Protobuf with explicit versions (not managed by Spring BOMs)
	implementation("io.grpc:grpc-services:1.58.0")
	implementation("io.grpc:grpc-stub:1.58.0")
	implementation("io.grpc:grpc-protobuf:1.58.0")
	implementation("io.grpc:grpc-netty-shaded:1.58.0")
	implementation("com.google.protobuf:protobuf-java:3.24.4")
	compileOnly("org.apache.tomcat:annotations-api:6.0.53") // javax.annotation.Generated, used by the generated gRPC code

	implementation("org.springframework.boot:spring-boot-starter-data-jpa")
	runtimeOnly("org.postgresql:postgresql")

	// Lombok with explicit version
	compileOnly("org.projectlombok:lombok:1.18.30")
	annotationProcessor("org.projectlombok:lombok:1.18.30")

	// Test dependencies - versions managed by BOM
	testImplementation("org.springframework.boot:spring-boot-starter-test")
	testImplementation("org.springframework.integration:spring-integration-test")
	testImplementation("org.springframework.kafka:spring-kafka-test")
	testImplementation("org.springframework.security:spring-security-test")
	testRuntimeOnly("com.h2database:h2")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// The CMS owns its contract, so the schema is read from there
val generateCmsClasses by tasks.registering(JavaExec::class) {
	val schema = file("../externals/CMS/cms.xsd")
	val output = layout.buildDirectory.dir("generated/sources/cms")
	inputs.file(schema)
	outputs.dir(output)
	classpath = xjc
	mainClass = "com.sun.tools.xjc.Driver"
	args("-quiet", "-no-header", "-p", "com.swiftlogic.esb.cms", "-d", output.get().asFile.path, schema.path)
	doFirst {
		output.get().asFile.deleteRecursively()
		output.get().asFile.mkdirs()
	}
}

// The protobuf contract is shared with the Go gateway
sourceSets {
	main {
		java {
			srcDir(generateCmsClasses)
		}
		proto {
			srcDir("../proto")
		}
	}
}

// Configure protobuf plugin
protobuf {
	protoc {
		artifact = "com.google.protobuf:protoc:3.24.4"
	}
	plugins {
		id("grpc") {
			artifact = "io.grpc:protoc-gen-grpc-java:1.58.0"
		}
	}
	generateProtoTasks {
		all().forEach {
			it.plugins {
				id("grpc") {
					option("@generated=omit")
				}
			}
		}
	}
}

tasks.withType<Test> {
	useJUnitPlatform()
}
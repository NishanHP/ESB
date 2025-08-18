const { time } = require('console');
const { Kafka } = require('kafkajs');
const { version } = require('os');

class KafkaProducer {
    constructor() {
        this.kafka = new Kafka({
            clientId: 'swift-logistic-producer',
            brokers: ['localhost:9092'],
            connectionTimeout: 10000,
            requestTimeout: 30000,
        });

        this.producer = this.kafka.producer({
            allowAutoTopicCreation: true,
            transactionTimeout: 60000,
        })

        this.isConnected = false;
    }

    async connect() {
        if (!this.isConnected) {
            await this.producer.connect();
            this.isConnected = true;
            console.log('Kafka producer connected');
        }
    }

    async disconnect() {
        if (this.isConnected) {
            await this.producer.disconnect();
            this.isConnected = false;
            console.log('Kafka producer disconnected');
        }
    }

    //intergration message wrapper

    createIntegrationMessage(messageType, payload, source, correlationId = null) {
        return {
            messageId: this.generateUUID(),
            correlationId: correlationId || this.generateUUID(),
            messageType: messageType,
            source: source,
            destination: 'ESB',
            timestamp: new Date().toISOString(),
            payload: payload,
            headers: {
                contentType: 'application/json',
                version: '1.0'
            },
            retryCount: 0,
            errorMessage: null
        }
    }

    async sendMessage(topic, key, message) {
        await this.connect();

        try {
            const result = await this.producer.send({
                topic: topic,
                messages: [{
                    key: key,
                    value: JSON.stringify(message),
                    timestamp: Date.now()
                }]
            })

            console.log(`Message sent to topic ${topic} with key ${key}`, result);
            return result;
        } catch (error) {
            console.error(`Failed to send message to topic ${topic} with key ${key}`, error);
            throw error;
        }
    }
    generateUUID() {
        return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, function (c) {
            const r = Math.random() * 16 | 0, v = c === 'x' ? r : (r & 0x3 | 0x8);
            return v.toString(16);
        });
    }
}

module.exports = KafkaProducer;
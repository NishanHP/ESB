const express = require('express');
const KafkaProducer = require('./kafka-producer');

const app = express();
const PORT = 3000;

// Middleware
app.use(express.json());
app.use(express.urlencoded({ extended: true }));

// Initialize Kafka Producer
const producer = new KafkaProducer();

const testOrderData = {
    orderId: 'ORDER123',
    customerId: 'CLIENT123',
    recipient: { name: 'John Doe', phone: '0771234567' },
    deliveryAddress: { street: '123 Main St', city: 'Matara', postalCode: '81000' },
    items: [
        { itemId: 'LAPTOP-1', name: 'Laptop', quantity: 1, unitPrice: 250000 },
        { itemId: 'CABLE-1', name: 'USB-C cable', quantity: 2, unitPrice: 1500 },
    ],
    totalAmount: 253000,
    currency: 'LKR',
    priority: 'HIGH',
}

// Routes for testing Kafka
app.post('/test-order', async (req, res) => {
    try {
        console.log('Received test order request:', req.body);
        
        // Use data from request body or fallback to test data
        const orderData = Object.keys(req.body).length > 0 ? req.body : testOrderData;
        
        // Connect to Kafka producer
        await producer.connect();
        
        // Create integration message
        const integrationMessage = producer.createIntegrationMessage(
            'NEW_ORDER',
            orderData,
            'WEB_PORTAL',
            `ORDER_${Date.now()}`
        );
        
        // Send message to Kafka
        const result = await producer.sendMessage('new-order', String(orderData.orderId), integrationMessage);
        
        res.status(200).json({
            success: true,
            message: 'Order sent to Kafka successfully',
            messageId: integrationMessage.messageId,
            correlationId: integrationMessage.correlationId,
            kafkaResult: result
        });
        
    } catch (error) {
        console.error('Error processing order:', error);
        res.status(500).json({
            success: false,
            message: 'Failed to send order to Kafka',
            error: error.message
        });
    }
});

// Simple GET route for health check
app.get('/health', (req, res) => {
    res.status(200).json({
        status: 'OK',
        message: 'Kafka test server is running',
        timestamp: new Date().toISOString()
    });
});

// Start the server
app.listen(PORT, () => {
    console.log(`Kafka test server is running on http://localhost:${PORT}`);
    console.log(`Health check: GET http://localhost:${PORT}/health`);
    console.log(`Test order: POST http://localhost:${PORT}/test-order`);
});

// Graceful shutdown
process.on('SIGINT', async () => {
    console.log('\nReceived SIGINT, shutting down gracefully...');
    await producer.disconnect();
    process.exit(0);
});

process.on('SIGTERM', async () => {
    console.log('\nReceived SIGTERM, shutting down gracefully...');
    await producer.disconnect();
    process.exit(0);
});

// if(require.main === module) {
//     const producer = new KafkaProducer();
//     producer.connect().then(() => {
//         const integrationMessage = producer.createIntegrationMessage(
//             'TEST_ORDER',
//             testOrderData,
//             'TEST_CLIENT',
//             'TEST_ORDER_001'
//         );

//         producer.sendMessage('orders.test', 'TEST_ORDER_001', integrationMessage)
//             .then(() => {
//                 console.log('Test order message sent successfully');
//                 return producer.disconnect();
//             })
//             .catch(err => {
//                 console.error('Error sending test order message:', err);
//                 return producer.disconnect();
//             });
//     }).catch(err => {
//         console.error('Error connecting Kafka producer:', err);
//     });
// }
// bin/kafka-console-consumer.sh --topic orders.new --from-beginning --bootstrap-server localhost:9092

const express = require('express');
const kafkaProducer = require('./kafka-producer');

class WebPortalService {
    constructor() {
        this.app = express();
        this.producer = new kafkaProducer
        this.setupRoutes();
    }

    setupRoutes() {
        this.app.use(express.json());

        //Submit nee order
        this.app.post('/api/orders', async (req, res) => {
            try {
                const orderData = {
                    orderId: req.body.orderId,
                    clientId: req.body.clientId,
                    customerName: req.body.customerName,
                    customerPhone: req.body.customerPhone,
                    customerAddress: req.body.customerAddress,
                    packages: req.body.packages,
                    status: 'RECEIVED',
                    createdAt: new Date().toISOString(),
                    priority: req.body.priority || 'NORMAL',
                    totalValue: req.body.totalValue
                
                }

                const intergrationMessage = this.producer.createIntegrationMessage(
                    'NEW_ORDER',
                    orderData,
                    'WEB_PORTAL',
                    orderData.orderId
                )

                await this.producer.sendMessage(
                    'orders.new',
                    orderData.orderId,
                    intergrationMessage
                )

                res.status
            } catch (error) {
                console.error('Error processing order:', error);
                res.status(500).json({ error: 'Failed to process order' });
            }
        });

        this.app.put('/api/orders/:orderId', async (req, res) => {
            try {
                const orderUpdate = {
                    orderId: req.params.orderId,
                    ...req.body,
                    updatedAt: new Date().toISOString()
                }

                const intergrationMessage = this.producer.createIntegrationMessage(
                    'UPDATE_ORDER',
                    orderUpdate,
                    'WEB_PORTAL',
                    req.params.orderId
                )

                await this.producer.sendMessage(
                    'orders.update',
                    req.params.orderId,
                    intergrationMessage
                )

                res.json({
                    success: true,
                    message: 'Order updated successfully',
                })
            } catch (error) {
                console.error('Error updating order:', error);
                res.status(500).json({ error: 'Failed to update order' });
            }
        });
    }
    start(port = 3000) {
            this.app.listen(port, () => {
                console.log(`Web portal service running on port ${port}`);
            });
    }
}
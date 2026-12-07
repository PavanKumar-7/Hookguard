export type WebhookEndpoint = {
  id: number
  name: string
  targetUrl: string
  active: boolean
}

export type CreateWebhookEndpointRequest = {
  name: string
  targetUrl: string
  active: true
}

export type CreateWebhookEndpointResponse = WebhookEndpoint & {
  signingSecret: string
}

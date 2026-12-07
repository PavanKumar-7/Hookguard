type ApiErrorBody = {
  message?: string
}

export class ApiRequestError extends Error {
  readonly status: number

  constructor(status: number, message: string) {
    super(message)
    this.name = 'ApiRequestError'
    this.status = status
  }
}

export async function readApiErrorMessage(
  response: Response,
  fallbackPrefix: string,
): Promise<string> {
  let errorMessage = `${fallbackPrefix} (HTTP ${response.status})`
  try {
    const errorBody = (await response.json()) as ApiErrorBody
    if (errorBody.message) {
      errorMessage = `${errorBody.message} (HTTP ${response.status})`
    }
  } catch {
    // Response body was empty or non-JSON; keep the HTTP status fallback.
  }
  return errorMessage
}

export async function createApiRequestError(
  response: Response,
  fallbackPrefix: string,
): Promise<ApiRequestError> {
  const message = await readApiErrorMessage(response, fallbackPrefix)
  return new ApiRequestError(response.status, message)
}

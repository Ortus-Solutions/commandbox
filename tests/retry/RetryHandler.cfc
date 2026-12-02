/**
 * Throw-away HttpHandler for the endpoint retry tests.  It fails the first N requests with a
 * chosen status, then serves a small payload, and counts every request it saw so a test can
 * assert how many download attempts were made.
 *
 * Instantiated in tests via:
 *
 *     var handlerCFC = new RetryHandler( failuresBeforeSuccess=1, failureStatus="503" );
 *     var handler = createDynamicProxy( handlerCFC, [ "com.sun.net.httpserver.HttpHandler" ] );
 *
 * The CFC instance is kept by the test (the proxy only exposes the HttpHandler interface), so
 * getRequestCount() is called on the instance, not the proxy.
 *
 * Note: a failing attempt costs exactly one request, but a *successful* download currently makes
 * several (observed: 4) loopback requests, so the tests assert exact counts only on the failure
 * paths and just assert success plus delta on the retry-and-succeed paths.
 */
component {

	function init(
		numeric failuresBeforeSuccess = 0,
		string failureStatus = "503",
		string body = "commandbox retry test payload"
	) {
		variables.failuresBeforeSuccess = arguments.failuresBeforeSuccess;
		variables.failureStatus = arguments.failureStatus;
		variables.body = arguments.body;
		variables.requestCount = createObject( "java", "java.util.concurrent.atomic.AtomicInteger" ).init( javacast( "int", 0 ) );
		return this;
	}

	function handle( required any exchange ) {
		var requestNumber = variables.requestCount.incrementAndGet();
		var responseBody = arguments.exchange.getResponseBody();

		try {
			if( requestNumber <= variables.failuresBeforeSuccess ) {
				arguments.exchange.sendResponseHeaders( val( variables.failureStatus ), -1 );
			} else {
				var bytes = variables.body.getBytes( "UTF-8" );
				arguments.exchange.sendResponseHeaders( 200, bytes.len() );
				responseBody.write( bytes );
			}
		} finally {
			// Flush and close the body explicitly - closing the exchange with an unflushed stream can
			// truncate the response, which makes the client see a failed read and ask again.
			try {
				responseBody.flush();
			} catch( any ignored ) {}
			responseBody.close();
			arguments.exchange.close();
		}
	}

	/**
	 * Number of requests seen so far.  Exposed so a test can assert on attempts rather than having
	 * to infer them from the download result.
	 */
	numeric function getRequestCount() {
		return variables.requestCount.get();
	}

}

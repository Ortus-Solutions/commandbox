/**
 * Manual tests for the retry behavior of the `http:` and `jar:` endpoints.
 *
 * These are about the retry loop itself, not package semantics, so each test stands up a
 * throw-away HTTP server on 127.0.0.1 that fails the first N requests with a chosen status and
 * then serves a payload.  The server counts every request it saw, which is how the tests prove
 * how many download attempts were made.
 *
 * Run from this directory with:
 *
 *     box task run taskFile=Task.cfc
 *
 * Add `target=<testName>` to run a single case.  Nothing here touches the network beyond
 * loopback, and nothing tracked in the repo is modified - the `endpoints.*.retryAttempts` values
 * a test sets are restored (or removed) afterwards.
 *
 * Counting notes: a *failed* attempt costs exactly one request, so the tests that assert an exact
 * count all fail on purpose and use the request count as the attempt count.  A *successful*
 * download makes more than one request to the same URL (observed: 4), so the tests where the
 * download eventually succeeds only assert that more than one attempt was needed.  That extra
 * request multiplication is pre-existing download behavior, not retry behavior.
 */
component {

	/**
	 * Discovers and runs every `@test`-annotated function in this CFC.
	 */
	function run( boolean verbose=false ) {
		variables.failures = [];
		var testFunctions = this.$bx.meta.functions.filter( function( functionMetadata ) {
			return functionMetadata.annotations.keyExists( "test" );
		} );

		testFunctions.each( function( functionMetadata ) {
			print.line().yellowLine( "── Running #functionMetadata.name# ──" ).toConsole();
			try {
				invoke( this, functionMetadata.name, { "verbose" : verbose } );
				print.greenLine( "✓ #functionMetadata.name# passed" ).toConsole();
			} catch( any e ) {
				variables.failures.append( {
					"name"    : functionMetadata.name,
					"message" : e.message,
					"detail"  : e.detail ?: ""
				} );
				print.redLine( "✗ #functionMetadata.name# failed" ).redLine( "  #e.message#" ).toConsole();
			}
		} );

		print.line().toConsole();
		print.line( "Endpoint retry tests: #testFunctions.len() - variables.failures.len()# passed, #variables.failures.len()# failed." ).toConsole();
		variables.failures.each( function( failure ) {
			print.redLine( "✗ #failure.name#: #failure.message#" ).toConsole();
		} );

		if( variables.failures.len() ) {
			error( "#variables.failures.len()# endpoint retry test(s) failed." );
		}
	}


	/**
	 * Asserts that a condition is true.
	 */
	private void function assertTrue( required boolean condition, required string message ) {
		if( !arguments.condition ) {
			error( arguments.message );
		}
	}

	/**
	 * Asserts that two values are equal.
	 */
	private void function assertEquals( required any expected, required any actual, string message="" ) {
		if( arguments.expected == arguments.actual ) {
			return;
		}

		var label = len( arguments.message ) ? arguments.message : "assertion";
		error( "#label# — expected [#arguments.expected#], received [#arguments.actual#]." );
	}


	// ==============================================================================================
	// http: endpoint
	// ==============================================================================================

	/**
	 * A 503 on the first attempt is transient, so the http endpoint must wait and try again rather
	 * than failing the download.
	 *
	 * @test
	 */
	function httpRetriesAServerError( boolean verbose=false ) {
		var failing = startServer( 1, "503" );
		try {
			withSetting( "endpoints.http.retryAttempts", 3, function() {
				downloadViaHttp( failing, verbose );
			} );
			assertTrue(
				failing.handler.getRequestCount() > 1,
				"a 503 must be retried, but the server only saw #failing.handler.getRequestCount()# request(s)"
			);
		} finally {
			stopServer( failing );
		}
	}

	/**
	 * 429 is Maven's rate limit response and must be retried with a pause, like 503.
	 *
	 * @test
	 */
	function httpRetriesARateLimit( boolean verbose=false ) {
		var failing = startServer( 1, "429" );
		try {
			withSetting( "endpoints.http.retryAttempts", 3, function() {
				downloadViaHttp( failing, verbose );
			} );
			assertTrue(
				failing.handler.getRequestCount() > 1,
				"a 429 must be retried, but the server only saw #failing.handler.getRequestCount()# request(s)"
			);
		} finally {
			stopServer( failing );
		}
	}

	/**
	 * A 404 is permanent; retrying it just wastes time.  The endpoint must give up after one try.
	 *
	 * @test
	 */
	function httpDoesNotRetryA404( boolean verbose=false ) {
		var failing = startServer( 99, "404" );
		try {
			var message = "";
			withSetting( "endpoints.http.retryAttempts", 3, function() {
				message = catchThrown( function() {
					downloadViaHttp( failing, verbose );
				} );
			} );
			assertTrue( message.len() != 0, "a 404 must fail the download" );
			assertEquals( 1, failing.handler.getRequestCount(), "a 404 must not be retried" );
		} finally {
			stopServer( failing );
		}
	}

	/**
	 * Other 5xx responses are retried immediately, and the endpoint must stop once the configured
	 * number of attempts is used up.
	 *
	 * @test
	 */
	function httpHonorsConfiguredAttempts( boolean verbose=false ) {
		var failing = startServer( 99, "500" );
		try {
			var message = "";
			withSetting( "endpoints.http.retryAttempts", 2, function() {
				message = catchThrown( function() {
					downloadViaHttp( failing, verbose );
				} );
			} );
			assertTrue( message.len() != 0, "a persistent 500 must fail the download" );
			assertEquals( 2, failing.handler.getRequestCount(), "the http setting must cap the attempts" );
		} finally {
			stopServer( failing );
		}
	}

	// ==============================================================================================
	// jar: endpoint
	// ==============================================================================================

	/**
	 * The jar endpoint retries the same way, and with nothing configured it falls back to the
	 * shared defaults.
	 *
	 * @test
	 */
	function jarRetriesAServerError( boolean verbose=false ) {
		var failing = startServer( 1, "503" );
		try {
			downloadViaJar( failing, verbose );
			assertTrue(
				failing.handler.getRequestCount() > 1,
				"a 503 must be retried, but the server only saw #failing.handler.getRequestCount()# request(s)"
			);
		} finally {
			stopServer( failing );
		}
	}

	/**
	 * With no jar setting, the broader http setting is the jar endpoint's fallback.
	 *
	 * @test
	 */
	function jarFallsBackToHttpSetting( boolean verbose=false ) {
		var failing = startServer( 99, "500" );
		try {
			var message = "";
			withSetting( "endpoints.http.retryAttempts", 2, function() {
				message = catchThrown( function() {
					downloadViaJar( failing, verbose );
				} );
			} );
			assertTrue( message.len() != 0, "a persistent 500 must fail the download" );
			assertEquals( 2, failing.handler.getRequestCount(), "the http setting must apply to the jar endpoint when jar is unset" );
		} finally {
			stopServer( failing );
		}
	}

	/**
	 * The most specific setting wins, so an explicit jar setting must beat the http setting.
	 *
	 * @test
	 */
	function jarSettingBeatsHttpSetting( boolean verbose=false ) {
		var failing = startServer( 99, "500" );
		try {
			var message = "";
			withSetting( "endpoints.http.retryAttempts", 2, function() {
				withSetting( "endpoints.jar.retryAttempts", 4, function() {
					message = catchThrown( function() {
						downloadViaJar( failing, verbose );
					} );
				} );
			} );
			assertTrue( message.len() != 0, "a persistent 500 must fail the download" );
			assertEquals( 4, failing.handler.getRequestCount(), "the jar setting must beat the http setting" );
		} finally {
			stopServer( failing );
		}
	}

	/**
	 * The maven endpoint overrides the jar endpoint for one JAR download by pushing
	 * BOX_HTTP_RETRY_ATTEMPTS, so that system setting must outrank the jar config setting.
	 *
	 * @test
	 */
	function pushedSystemSettingBeatsJarSetting( boolean verbose=false ) {
		var failing = startServer( 99, "500" );
		var systemSettings = getInstance( "systemSettings" );
		var previous = systemSettings.getSystemSetting( "BOX_HTTP_RETRY_ATTEMPTS", "" );
		try {
			systemSettings.setSystemSetting( "BOX_HTTP_RETRY_ATTEMPTS", 2 );
			var message = "";
			withSetting( "endpoints.jar.retryAttempts", 4, function() {
				message = catchThrown( function() {
					downloadViaJar( failing, verbose );
				} );
			} );
			assertTrue( message.len() != 0, "a persistent 500 must fail the download" );
			assertEquals( 2, failing.handler.getRequestCount(), "the pushed system setting must override the jar setting" );
		} finally {
			systemSettings.setSystemSetting( "BOX_HTTP_RETRY_ATTEMPTS", previous );
			stopServer( failing );
		}
	}

	// ==============================================================================================
	// Helpers
	// ==============================================================================================

	/**
	 * Starts a throw-away HTTP server on 127.0.0.1 (ephemeral port) that fails the first
	 * `failuresBeforeSuccess` requests with `failureStatus` and then serves a payload.
	 *
	 * Returns { server, handler, url, packageUrl }.
	 */
	private struct function startServer( required numeric failuresBeforeSuccess, required string failureStatus ) {
		var handlerCFC = new RetryHandler(
			failuresBeforeSuccess = arguments.failuresBeforeSuccess,
			failureStatus         = arguments.failureStatus
		);
		var handler = createDynamicProxy( handlerCFC, [ "com.sun.net.httpserver.HttpHandler" ] );
		var httpServer = createObject( "java", "com.sun.net.httpserver.HttpServer" ).create(
			createObject( "java", "java.net.InetSocketAddress" ).init( "127.0.0.1", 0 ),
			0
		);
		httpServer.createContext( "/", handler );
		httpServer.start();

		var port = httpServer.getAddress().getPort();
		return {
			"server" : httpServer,
			"handler" : handlerCFC,
			// The http endpoint is handed the endpoint ID with its "http:" prefix already stripped,
			// so it receives a scheme-relative "//host/path" and re-adds the scheme itself.
			"packageUrl" : "//127.0.0.1:#port#/payload.bin",
			"url"        : "http://127.0.0.1:#port#/payload.bin"
		};
	}

	/**
	 * Stops a server returned by startServer().
	 */
	private void function stopServer( required struct serverInfo ) {
		arguments.serverInfo.server.stop( 0 );
	}

	/**
	 * Downloads through the real http endpoint - just the zip-fetch half, so the retry behavior is
	 * exercised without needing the payload to be a valid package archive.
	 */
	private void function downloadViaHttp( required struct serverInfo, boolean verbose=false ) {
		var job = getInstance( "interactiveJob" );
		job.start( "Downloading test payload", 1 );
		try {
			getInstance( "endpointService" )
				.getEndpoint( "http" )
				.resolvePackageZip( arguments.serverInfo.packageUrl );
		} finally {
			job.complete( false );
		}
	}

	/**
	 * Downloads through the real jar endpoint.  Any bytes will do - the jar endpoint stores the
	 * file and spoofs a box.json rather than unzipping anything.
	 */
	private void function downloadViaJar( required struct serverInfo, boolean verbose=false ) {
		var job = getInstance( "interactiveJob" );
		job.start( "Downloading test JAR", 1 );
		try {
			getInstance( "endpointService" )
				.getEndpoint( "jar" )
				.resolvePackage( package = arguments.serverInfo.url, verbose = arguments.verbose );
		} finally {
			job.complete( false );
		}
	}

	/**
	 * Runs a callback with a config setting applied, restoring whatever was there before (including
	 * removing the setting entirely when it did not exist) afterwards.
	 */
	private void function withSetting( required string name, required any value, required any callback ) {
		var captured = captureConfigSetting( arguments.name );
		try {
			getInstance( "configService" ).setSetting( arguments.name, arguments.value, false, true );
			arguments.callback();
		} finally {
			restoreConfigSetting( arguments.name, captured );
		}
	}

	/**
	 * Captures a config setting (including whether it existed) so a test can restore it afterwards.
	 */
	private struct function captureConfigSetting( required string name ) {
		var sentinel = "setting-was-absent";
		var current = getInstance( "configService" ).getSetting( arguments.name, sentinel );
		if( current == sentinel ) {
			return { "exists" : false, "value" : "" };
		}
		return { "exists" : true, "value" : current };
	}

	/**
	 * Restores a setting captured by captureConfigSetting().
	 */
	private void function restoreConfigSetting( required string name, required struct captured ) {
		var configService = getInstance( "configService" );
		if( arguments.captured.exists ) {
			configService.setSetting( arguments.name, arguments.captured.value, false, true );
		} else {
			configService.removeSetting( arguments.name, true );
		}
	}

	/**
	 * Runs a callback and returns the message of whatever it threw, or an empty string on success.
	 */
	private string function catchThrown( required any callback ) {
		try {
			arguments.callback();
		} catch( any e ) {
			// Never accept a harness-level failure as proof that the behavior under test failed.
			if( e.message.findNoCase( "No active job" ) ) {
				rethrow;
			}
			return e.message;
		}

		return "";
	}

}

/**
*********************************************************************************
* Copyright Since 2014 CommandBox by Ortus Solutions, Corp
* www.coldbox.org | www.ortussolutions.com
********************************************************************************
* @author Brad Wood, Luis Majano, Denny Valliant
*
* I am the Jar endpoint.  I get bare jar files from an HTTP URL.
* I will spoof a package around the jar so CommandBox doesn't try to unzip the jar itself.
*/
component accessors=true implements="IEndpoint" singleton {

	// DI
	property name="consoleLogger"			inject="logbox:logger:console";
	property name="tempDir" 				inject="tempDir@constants";
	property name="progressableDownloader" 	inject="ProgressableDownloader";
	property name="progressBar" 			inject="ProgressBar";
	property name="CR" 						inject="CR@constants";
	property name='JSONService'				inject='JSONService';
	property name='wirebox'					inject='wirebox';
	property name='S3Service'				inject='S3Service';
	property name='configService'			inject='configService';
	property name='systemSettings'			inject='systemSettings';

	// Properties
	property name="namePrefixes" type="string";

	function init() {
		setNamePrefixes( 'jar' );
		variables.defaultVersion = '0.0.0';
		return this;
	}

	public string function resolvePackage( required string package, string currentWorkingDirectory="", boolean verbose=false ) {

		if( configService.getSetting( 'offlineMode', false ) ) {
			throw( 'Can''t download [#getNamePrefixes()#:#package#], CommandBox is in offline mode.  Go online with [config set offlineMode=false].', 'endpointException' );
		}

		var job = wirebox.getInstance( 'interactiveJob' );
		var folderName = tempDir & '/' & 'temp#createUUID()#';
		var fullJarPath = folderName & '/' & getDefaultName( package ) & '.jar';
		var fullBoxJSONPath = folderName & '/box.json';
		directoryCreate( folderName );

		job.addLog( "Downloading [#package#]" );

		var packageUrl = package.startsWith('s3://') ? S3Service.generateSignedURL(package, verbose) : package;

		// Retry transient failures such as rate limiting (429) and server errors (5xx).  The most
		// specific setting wins: a caller (the Maven endpoint) can push BOX_HTTP_RETRY_ATTEMPTS,
		// otherwise the jar setting applies, falling back to the broader http setting.
		var systemAttempts = systemSettings.getSystemSetting( 'BOX_HTTP_RETRY_ATTEMPTS', '' );
		var maxAttempts = val( len( systemAttempts )
			? systemAttempts
			: configService.getSetting( 'endpoints.jar.retryAttempts', configService.getSetting( 'endpoints.http.retryAttempts', 3 ) ) );
		if( maxAttempts < 1 ) {
			maxAttempts = 1;
		}
		var attempt = 0;
		while( attempt++ < maxAttempts ) {
			try {
				// Download File
				progressableDownloader.download(
					packageUrl, // URL to package
					fullJarPath, // Place to store it locally
					function( status ) {
						progressBar.update( argumentCollection = status );
					},
					function( newURL ) {
						job.addLog( "Redirecting to: '#arguments.newURL#'..." );
					}
				);
				// Download succeeded, no need to retry
				break;
			} catch( UserInterruptException var e ) {
				directoryDelete( folderName, true );
				rethrow;
			} catch( Any var e ) {
				// Remove any partial download so the next attempt starts clean
				if( fileExists( fullJarPath ) ) {
					fileDelete( fullJarPath );
				}

				// Bail out if we're out of attempts or the error will never fix itself
				if( attempt >= maxAttempts || !isRetryableDownload( e ) ) {
					directoryDelete( folderName, true );
					throw( '#e.message##CR##e.detail#', 'endpointException' );
				}

				var statusCode = getDownloadStatusCode( e );
				if( statusCode == 429 ) {
					job.addLog( "Attempt #attempt# of #maxAttempts# was rate limited (429).  Sleeping 2 seconds before retrying..." );
					sleep( 2000 );
				} else if( statusCode == 503 ) {
					job.addLog( "Attempt #attempt# of #maxAttempts# found the remote server unavailable (503).  Sleeping 2 seconds before retrying..." );
					sleep( 2000 );
				} else if( statusCode ) {
					job.addLog( "Attempt #attempt# of #maxAttempts# failed with status #statusCode#.  Retrying immediately..." );
				} else {
					job.addLog( "Attempt #attempt# of #maxAttempts# failed - #e.message#.  Retrying immediately..." );
				}
			}
		}


		// Spoof a box.json so this looks like a package
		var boxJSON = {
			'name' : '#getDefaultName( package )#.jar',
			'slug' : getDefaultName( package ),
			'version' : guessVersionFromURL( package ),
			'location' : 'jar:#package#',
			'type' : 'jars'
		};
		JSONService.writeJSONFile( fullBoxJSONPath, boxJSON );

		// Here is where our alleged so-called "package" lives.
		return folderName;

	}

	public function getDefaultName( required string package ) {

		// Strip protocol and host to reveal just path and query string
		package = package.reReplaceNoCase( '^([\w:]+)?//.*?/', '' );

		// Check and see if the name of the jar appears somewhere in the URL and use that as the package name
		// https://search.maven.org/remotecontent?filepath=jline/jline/3.0.0.M1/jline-3.0.0.M1.jar
		// https://site.com/path/to/package-1.0.0.jar

		// If we see /foo.jar or name=foo.jar or ?foo.jar
		if( package.reFindNoCase( '[/\?=](.*\.jar)' ) ) {
			// Then strip the name and remove extension
			// Note the first .* is greedy so in the case of
			// https://site.com/path/to/file.jar?name=custom.jar
			// the regex will extract the last match, i.e. "custom"
			return package.reReplaceNoCase( '.*[/\?=](.*\.jar).*', '\1' ).left( -4 );
		}

		// We give up, so just make the entire URL a slug
		return reReplaceNoCase( package, '[^a-zA-Z0-9]', '', 'all' );
	}

	public function getUpdate( required string package, required string version, boolean verbose=false ) {
		var packageVersion = guessVersionFromURL( package );
		// No version could be determined from package URL
		if( packageVersion == defaultVersion ) {
			return {
				isOutdated = true,
				version = 'unknown'
			};
		// Our package URL has a version and it's the same as what's installed
		} else if( version == packageVersion ) {
			return {
				isOutdated = false,
				version = packageVersion
			};
		// our package URL has a versiion and it's not what's installed
		} else {
			return {
				isOutdated = true,
				version = packageVersion
			};
		}
	}

	private function guessVersionFromURL( required string package ) {
		var version = package;
		if( version contains '/' ) {
			var version = version
				.reReplaceNoCase( '^([\w:]+)?//', '' )
				.listRest( '/\' );
		}
		if( version.refindNoCase( '.*([0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}).*' ) ) {
			version = version.reReplaceNoCase( '.*([0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}).*', '\1' );
		} else {
			version = defaultVersion;
		}
		return version;
	}

	/**
	 * Pull the numeric HTTP status code out of a failed download.  Returns 0 if the
	 * exception doesn't carry one, which means no HTTP response was ever received.
	 * @e The exception thrown by the download
	 */
	private numeric function getDownloadStatusCode( required any e ) {
		// The downloader sets errorCode to the HTTP status for non-2xx responses
		if( structKeyExists( arguments.e, 'errorCode' ) && isNumeric( arguments.e.errorCode ) ) {
			return val( arguments.e.errorCode );
		}
		return 0;
	}

	/**
	 * Decide whether a failed download is worth another attempt.
	 * Rate limiting and server-side errors are transient; client-side errors are not.
	 * @e The exception thrown by the download
	 */
	private boolean function isRetryableDownload( required any e ) {
		// A downloadException means we got a real HTTP response, so the status code decides.
		// Anything else never reached the server - DNS failure, refused connection, read
		// timeout, dropped socket - so there's no status to judge and it's worth a retry.
		if( arguments.e.type != 'downloadException' ) {
			return true;
		}

		var statusCode = getDownloadStatusCode( arguments.e );

		// Rate limited, or a transient server side error.  404, 403, 400, etc are permanent.
		return statusCode == 429 || statusCode >= 500;
	}

}

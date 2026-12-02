/**
*********************************************************************************
* Copyright Since 2014 CommandBox by Ortus Solutions, Corp
* www.coldbox.org | www.ortussolutions.com
********************************************************************************
* @author Brad Wood, Luis Majano, Denny Valliant
*
* I am the HTTP endpoint.  I get packages from an HTTP URL.
*/
component accessors=true implements="IEndpoint" singleton {

	// DI
	property name="consoleLogger"			inject="logbox:logger:console";
	property name="tempDir" 				inject="tempDir@constants";
	property name="artifactService" 		inject="ArtifactService";
	property name="fileEndpoint"			inject="commandbox.system.endpoints.TempFile";
	property name="progressableDownloader" 	inject="ProgressableDownloader";
	property name="progressBar" 			inject="ProgressBar";
	property name="CR" 						inject="CR@constants";
	property name='wirebox'					inject='wirebox';
	property name="semanticVersion"			inject="provider:semanticVersion@semver";
	property name='semverRegex'				inject='semverRegex@constants';
	property name='configService'			inject='configService';

	// Properties
	property name="namePrefixes" type="string";

	function init() {
		setNamePrefixes( 'HTTP' );
		return this;
	}

	public string function resolvePackage( required string package, string currentWorkingDirectory="", boolean verbose=false ) {
		// Defer to file endpoint
		return fileEndpoint.resolvePackage(
			resolvePackageZip( package, arguments.verbose ),
			currentWorkingDirectory,
			arguments.verbose
		);

	}

	public string function resolvePackageZip( required string package, boolean verbose=false ) {
		var binaryHash = '';
		//  Check if a hash is in the URL and if so, strip it out
		if( package contains '##' ) {
			binaryHash = package.listLast( '##' );
			package = package.listFirst( '##' );
		}

		if( configService.getSetting( 'offlineMode', false ) ) {
			throw( 'Can''t download [#getNamePrefixes()#:#package#], CommandBox is in offline mode.  Go online with [config set offlineMode=false].', 'endpointException' );
		}

		var job = wirebox.getInstance( 'interactiveJob' );

		var fileName = 'temp#createUUID()#.zip';
		var fullPath = tempDir & '/' & fileName;

		job.addLog( "Downloading [#getNamePrefixes().replaceNoCase( '+cached', '' ) & ':' & package#]" );

		// Retry transient failures such as rate limiting (429) and server errors (5xx)
		var maxAttempts = val( configService.getSetting( 'endpoints.http.retryAttempts', 3 ) );
		if( maxAttempts < 1 ) {
			maxAttempts = 1;
		}
		var attempt = 0;
		while( attempt++ < maxAttempts ) {
			try {
				// Download File
				progressableDownloader.download(
					getNamePrefixes().replaceNoCase( '+cached', '' ) & ':' & package, // URL to package
					fullPath, // Place to store it locally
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
				if( fileExists( fullPath ) ) { fileDelete( fullPath ); }
				rethrow;
			} catch( Any var e ) {
				if( fileExists( fullPath ) ) { fileDelete( fullPath ); }

				// Bail out if we're out of attempts or the error will never fix itself
				if( attempt >= maxAttempts || !isRetryableDownload( e ) ) {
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

		// Validate the binary hash
		if( len( binaryHash ) ) {
			var downloadedBinaryHash = hash( fileReadBinary( fullPath ), "MD5" );
			if( binaryHash != downloadedBinaryHash ) {
				throw( 'The hash of the downloaded file [#downloadedBinaryHash#] doesn''t match the excepted hash [#binaryHash#] #fullPath#', 'endpointException' );
			}
		}

		return fullPath;
	}

	public function getDefaultName( required string package ) {

		// strip query string
		var baseURL = listFirst( arguments.package, '?' );

		// GitHub zip downloads tend to be called useless things like "master"
		// https://github.com/Ortus-Solutions/commandbox-docs/archive/master.zip
		if( baseURL contains 'github.com' ) {
			// Ortus-Solutions/commandbox-docs/archive/master.zip
			var path = mid( baseURL, findNoCase( 'github.com', baseURL ) + 10, len( baseURL ) );
			if( listLen( path, '/' ) >= 2 ) {
				// commandbox-docs
				return listGetAt( path, 2, '/' );
			}
		}

		// Find last segment of URL (may or may not be a file)
		var fileName = listLast( baseURL, '/' );

		// Check for file extension in URL
		var fileNameListLen = listLen( fileName, '.' );
		if( fileNameListLen > 1 && listLast( fileName, '.' ) == 'zip' ) {
			return listDeleteAt( fileName, fileNameListLen, '.' );
		}
		return reReplaceNoCase( arguments.package, '[^a-zA-Z0-9]', '', 'all' );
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

	public function getUpdate( required string package, required string version, boolean verbose = false ) {
		// If we're coming through the http+cached or https+cached endpoint, strip this out
		package = package.replaceNoCase( '+cached', '' );
		// Check to see if a semver exists in the URL and if so use that
		var versionMatch = reMatch( semverRegex, package.reReplaceNoCase( '(https?:)?//', '' ).listRest( '/\' ) );

		if ( versionMatch.len() ) {
			return {
				isOutdated: semanticVersion.isNew( current = arguments.version, target = versionMatch.last() ),
				version: versionMatch.last()
			};
		}

		// Did not find a version in the URL so assume package is outdated
		return {
			isOutdated: true,
			version: 'unknown'
		};
	}

}

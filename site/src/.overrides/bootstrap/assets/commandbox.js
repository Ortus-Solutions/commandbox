/*
 * Behavior for the CommandBox home page (home.bxm): rotating headline word,
 * install box, terminal animations, the command explorer, the recordings
 * player, code tabs, copy buttons and scroll reveal. Plain JS, no dependencies.
 */
( function () {
	"use strict";
	var reduce = window.matchMedia && window.matchMedia( "(prefers-reduced-motion: reduce)" ).matches;
	function $( s, r ) { return ( r || document ).querySelector( s ); }
	function $$( s, r ) { return Array.prototype.slice.call( ( r || document ).querySelectorAll( s ) ); }
	function sleep( ms ) { return new Promise( function ( r ) { setTimeout( r, ms ); } ); }
	function esc( t ) { return String( t ).replace( /&/g, "&amp;" ).replace( /</g, "&lt;" ); }
	function copyText( text, btn, label ) {
		try {
			navigator.clipboard.writeText( text ).then( function () {
				btn.textContent = "Copied";
				setTimeout( function () { btn.textContent = label || "Copy"; }, 1400 );
			}, function () { btn.textContent = "Press Ctrl C"; } );
		} catch ( e ) { btn.textContent = "Press Ctrl C"; }
	}

	/* rotating headline word */
	var rot = $( "#cb-rot" );
	if ( rot && !reduce ) {
		var words = [ "tests.", "BoxLang.", "servers.", "CFML.", "packages.", "tasks.", "Java apps." ], wi = 0;
		setInterval( function () {
			rot.classList.add( "out" );
			setTimeout( function () { wi = ( wi + 1 ) % words.length; rot.textContent = words[ wi ]; rot.classList.remove( "out" ); }, 350 );
		}, 2600 );
	}

	/* install box */
	$$( "#cb-inst .tabs button" ).forEach( function ( b ) {
		b.onclick = function () {
			$$( "#cb-inst .tabs button" ).forEach( function ( x ) { x.classList.remove( "on" ); } );
			b.classList.add( "on" );
			$( "#cb-icmd" ).textContent = b.dataset.c;
		};
	} );
	var icopy = $( "#cb-icopy" );
	if ( icopy ) { icopy.onclick = function () { copyText( $( "#cb-icmd" ).textContent, icopy, "Copy" ); }; }

	/* hero terminal */
	var term = $( "#cb-term" );
	if ( term ) {
		var script = [
			[ "c", "box install coldbox" ], [ "o", "✓ Resolved coldbox from ForgeBox" ], [ "o", "✓ 1 package installed" ],
			[ "c", "box server start" ], [ "o", "✓ Embedded server up on http://127.0.0.1:8080" ], [ "d", "  engine: BoxLang" ],
			[ "c", "box testbox run" ], [ "o", "✓ 42 specs passed (sample output)" ]
		];
		var addLine = function () { var d = document.createElement( "div" ); d.className = "l"; term.appendChild( d ); return d; };
		var play = async function () {
			while ( true ) {
				term.innerHTML = "";
				for ( var i = 0; i < script.length; i++ ) {
					var s = script[ i ], d = addLine();
					if ( s[ 0 ] === "c" ) {
						d.innerHTML = '<span class="pm">$ </span><span></span>';
						var sp = d.lastChild;
						for ( var j = 1; j <= s[ 1 ].length; j++ ) { sp.textContent = s[ 1 ].slice( 0, j ); await sleep( 38 ); }
						await sleep( 380 );
					} else {
						d.className = "l " + ( s[ 0 ] === "o" ? "ok" : "d" );
						d.textContent = s[ 1 ];
						await sleep( 260 );
					}
				}
				await sleep( 3200 );
			}
		};
		if ( reduce ) {
			script.forEach( function ( s ) {
				var d = addLine();
				if ( s[ 0 ] === "c" ) { d.innerHTML = '<span class="pm">$ </span>' + esc( s[ 1 ] ); }
				else { d.className = "l " + ( s[ 0 ] === "o" ? "ok" : "d" ); d.textContent = s[ 1 ]; }
			} );
		} else { play(); }
	}

	/* command explorer */
	var groups = {
		Packages: [
			[ "box install coldbox", "Install from ForgeBox", [ "✓ Resolving coldbox from ForgeBox", "✓ Installed coldbox", "✓ Updated box.json" ] ],
			[ "box list", "Show installed packages", [ "my-app", "└── coldbox" ] ],
			[ "box update", "Update within your ranges", [ "✓ 1 package checked", "✓ Everything is up to date" ] ],
			[ "box publish", "Publish to ForgeBox", [ "✓ Packaged my-package", "✓ Published to ForgeBox" ] ]
		],
		Servers: [
			[ "box server start", "Start an embedded server", [ "✓ Starting server", "✓ Up on http://127.0.0.1:8080", "  engine: BoxLang" ] ],
			[ "box server list", "See every server", [ "my-app   running   8080" ] ],
			[ "box server stop", "Stop it again", [ "✓ Server stopped" ] ]
		],
		Automation: [
			[ "box run-script lint", "Run a script from box.json", [ "> lint", "✓ 0 problems" ] ],
			[ "box task run build", "Run a task", [ "✓ Build ready" ] ],
			[ "box repl", "Open the BoxLang REPL", [ "BoxLang REPL", "bx> 1 + 1", "2" ] ]
		],
		Testing: [
			[ "box testbox run", "Run your specs", [ "✓ 42 specs passed", "  0 failures, 0 errors" ] ],
			[ "box testbox watch", "Re-run on every save", [ "Watching for changes", "✓ 42 specs passed" ] ]
		]
	};
	var cterm = $( "#cb-cterm" );
	if ( cterm ) {
		var cgKeys = Object.keys( groups ), cg = cgKeys[ 0 ], ctok = 0, curCmd = "";
		var runCmd = async function ( c ) {
			var my = ++ctok;
			curCmd = c[ 0 ];
			cterm.innerHTML = "";
			var d = document.createElement( "div" );
			d.className = "l";
			d.innerHTML = '<span class="pm">$ </span><span></span>';
			cterm.appendChild( d );
			var sp = d.lastChild;
			for ( var j = 1; j <= c[ 0 ].length; j++ ) { if ( my !== ctok ) { return; } sp.textContent = c[ 0 ].slice( 0, j ); await sleep( reduce ? 0 : 32 ); }
			await sleep( reduce ? 0 : 300 );
			for ( var i = 0; i < c[ 2 ].length; i++ ) {
				if ( my !== ctok ) { return; }
				var o = document.createElement( "div" );
				o.className = "l ok";
				o.textContent = c[ 2 ][ i ];
				cterm.appendChild( o );
				await sleep( reduce ? 0 : 230 );
			}
		};
		var drawGroup = function () {
			$( "#cb-cgroups" ).innerHTML = cgKeys.map( function ( k ) { return '<button data-k="' + k + '" class="' + ( k === cg ? "on" : "" ) + '">' + k + "</button>"; } ).join( "" );
			$( "#cb-clist" ).innerHTML = groups[ cg ].map( function ( c, i ) { return '<button data-i="' + i + '"><code>' + c[ 0 ] + "</code><span>" + c[ 1 ] + "</span></button>"; } ).join( "" );
			$( "#cb-clist button" ).classList.add( "on" );
			runCmd( groups[ cg ][ 0 ] );
		};
		document.addEventListener( "click", function ( e ) {
			var g = e.target.closest( "#cb-cgroups button" );
			if ( g ) { cg = g.dataset.k; drawGroup(); return; }
			var b = e.target.closest( "#cb-clist button" );
			if ( b ) { $$( "#cb-clist button" ).forEach( function ( x ) { x.classList.remove( "on" ); } ); b.classList.add( "on" ); runCmd( groups[ cg ][ +b.dataset.i ] ); }
		} );
		var ccopy = $( "#cb-ccopy" );
		if ( ccopy ) { ccopy.onclick = function () { copyText( curCmd, ccopy, "Copy" ); }; }
		drawGroup();
	}

	/* recordings player */
	var rterm = $( "#cb-rterm" );
	if ( rterm ) {
		var casts = [
			{ n: "Start a server", d: "~/my-app", e: [ [ 300, "c", "box server start" ], [ 1700, "o", "Starting server in /my-app" ], [ 2300, "o", "✓ Resolved the BoxLang engine" ], [ 2900, "o", "✓ Up on http://127.0.0.1:8080" ], [ 3500, "d", "  press Ctrl+C to stop" ] ] },
			{ n: "Install packages", d: "~/my-app", e: [ [ 300, "c", "box install coldbox" ], [ 1500, "o", "✓ Resolved coldbox from ForgeBox" ], [ 2000, "o", "✓ Installed coldbox" ], [ 2600, "c", "box install testbox --saveDev" ], [ 3900, "o", "✓ Installed testbox (dev)" ], [ 4500, "c", "box list" ], [ 5200, "o", "my-app" ], [ 5300, "o", "├── coldbox" ], [ 5400, "o", "└── testbox (dev)" ] ] },
			{ n: "Scaffold an app", d: "~/projects", e: [ [ 300, "c", "box install coldbox-cli" ], [ 1500, "o", "✓ Installed coldbox-cli" ], [ 2100, "c", "box coldbox create app name=my-app" ], [ 3700, "o", "✓ Created app skeleton" ], [ 4200, "o", "✓ Installed dependencies" ], [ 4700, "c", "cd my-app && box server start" ], [ 6000, "o", "✓ Up on http://127.0.0.1:8080" ] ] },
			{ n: "Run tests", d: "~/my-app", e: [ [ 300, "c", "box testbox run" ], [ 1500, "o", "Running 42 specs" ], [ 2200, "o", "✓ 42 passed" ], [ 2500, "o", "  0 failures, 0 errors" ] ] }
		];
		var ci = 0, rpos = 0, rplaying = true, rlast = 0, seek = $( "#cb-rseek" );
		var dur = function ( c ) { return c.e[ c.e.length - 1 ][ 0 ] + 1800; };
		var fmt = function ( ms ) { var t = Math.round( ms / 1000 ); return Math.floor( t / 60 ) + ":" + ( "0" + t % 60 ).slice( -2 ); };
		var setico = function () { $( "#cb-rico" ).firstElementChild.setAttribute( "href", "#" + ( rplaying ? "cb-i-pause" : "cb-i-play" ) ); };
		var rdraw = function () {
			var c = casts[ ci ], h = "";
			c.e.forEach( function ( e ) {
				if ( e[ 0 ] > rpos ) { return; }
				if ( e[ 1 ] === "c" ) {
					var n = Math.min( e[ 2 ].length, Math.floor( ( rpos - e[ 0 ] ) / 40 ) + 1 );
					h += '<div class="l"><span class="pm">$ </span>' + esc( e[ 2 ].slice( 0, n ) ) + ( n >= e[ 2 ].length ? "" : '<span class="cb-cur"></span>' ) + "</div>";
				} else { h += '<div class="l ' + ( e[ 1 ] === "o" ? "ok" : "d" ) + '">' + esc( e[ 2 ] ) + "</div>"; }
			} );
			if ( rterm.dataset.h !== h ) { rterm.innerHTML = h; rterm.dataset.h = h; }
			seek.value = Math.round( rpos / dur( c ) * 1000 );
			$( "#cb-rtime" ).textContent = fmt( rpos ) + " / " + fmt( dur( c ) );
		};
		var rloop = function ( ts ) {
			if ( rplaying ) {
				rpos += Math.min( 60, ts - rlast );
				if ( rpos >= dur( casts[ ci ] ) ) { rpos = dur( casts[ ci ] ); rplaying = false; setico(); }
			}
			rlast = ts;
			rdraw();
			requestAnimationFrame( rloop );
		};
		var rtabs = function () {
			$( "#cb-rtabs" ).innerHTML = casts.map( function ( c, i ) { return '<button data-ci="' + i + '" class="' + ( i === ci ? "on" : "" ) + '">' + c.n + "</button>"; } ).join( "" );
			$( "#cb-rtitle" ).textContent = casts[ ci ].d;
		};
		rtabs();
		document.addEventListener( "click", function ( e ) {
			var b = e.target.closest( "#cb-rtabs button" );
			if ( b ) { ci = +b.dataset.ci; rpos = 0; rplaying = !reduce; rtabs(); setico(); if ( reduce ) { rpos = dur( casts[ ci ] ); } }
		} );
		$( "#cb-rplay" ).onclick = function () { if ( !rplaying && rpos >= dur( casts[ ci ] ) ) { rpos = 0; } rplaying = !rplaying; setico(); };
		seek.oninput = function () { rpos = seek.value / 1000 * dur( casts[ ci ] ); rplaying = false; setico(); };
		if ( reduce ) { rplaying = false; rpos = dur( casts[ 0 ] ); setico(); }
		requestAnimationFrame( function ( t ) { rlast = t; rloop( t ); } );
	}

	/* code tabs */
	var cpre = $( "#cb-cpre" );
	if ( cpre ) {
		var codes = [
			'<span class="v">{</span>\n  <span class="f">"name"</span>: <span class="s">"my-app"</span>,\n  <span class="f">"dependencies"</span>: <span class="v">{</span>\n    <span class="f">"coldbox"</span>: <span class="s">"^8.0.0"</span>,\n    <span class="f">"cbvalidation"</span>: <span class="s">"^4.0.0"</span>\n  <span class="v">}</span>,\n  <span class="f">"scripts"</span>: <span class="v">{</span> <span class="f">"test"</span>: <span class="s">"testbox run"</span> <span class="v">}</span>\n<span class="v">}</span>',
			'<span class="v">{</span>\n  <span class="f">"name"</span>: <span class="s">"my-app"</span>,\n  <span class="f">"web"</span>: <span class="v">{</span> <span class="f">"http"</span>: <span class="v">{</span> <span class="f">"port"</span>: <span class="n">8080</span> <span class="v">}</span>, <span class="f">"rewrites"</span>: <span class="v">{</span> <span class="f">"enable"</span>: <span class="n">true</span> <span class="v">}</span> <span class="v">}</span>\n<span class="v">}</span>',
			'<span class="c">// illustrative task</span>\n<span class="k">class</span> <span class="f">Build</span> <span class="v">{</span>\n  <span class="k">function</span> <span class="f">run</span>() <span class="v">{</span>\n    command( <span class="s">"testbox run"</span> ).run();\n    print.greenLine( <span class="s">"Build ready"</span> );\n  <span class="v">}</span>\n<span class="v">}</span>'
		];
		cpre.innerHTML = codes[ 0 ];
		$$( "#cb-ct button" ).forEach( function ( b ) {
			b.onclick = function () { $$( "#cb-ct button" ).forEach( function ( x ) { x.classList.remove( "on" ); } ); b.classList.add( "on" ); cpre.innerHTML = codes[ +b.dataset.t ]; };
		} );
	}

	/* module copy buttons */
	document.addEventListener( "click", function ( e ) {
		var b = e.target.closest( ".cb-cpb" );
		if ( b ) { copyText( b.dataset.cp, b, "Copy" ); }
	} );

	/* scroll reveal: content stays visible unless it starts below the fold */
	if ( !reduce && "IntersectionObserver" in window ) {
		var io = new IntersectionObserver( function ( es ) {
			es.forEach( function ( e ) { if ( e.isIntersecting ) { e.target.classList.remove( "pre" ); io.unobserve( e.target ); } } );
		}, { threshold: .12 } );
		$$( ".cb-rv" ).forEach( function ( el ) {
			if ( el.getBoundingClientRect().top > window.innerHeight ) { el.classList.add( "pre" ); io.observe( el ); }
		} );
		setTimeout( function () { $$( ".cb-rv.pre" ).forEach( function ( el ) { if ( el.getBoundingClientRect().top < window.innerHeight ) { el.classList.remove( "pre" ); } } ); }, 1500 );
	}
} )();

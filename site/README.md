# commandbox.boxlang.io

The CommandBox website, built with [bx-sites](https://github.com/ortus-boxlang/bx-sites) and published to GitHub Pages.

```text
site/
├── bxsites.yaml         site config, including the latestVersion variable
└── src/                 content root (source: src)
    ├── index.md         home page (layout: home)
    ├── get-started/     install guide
    ├── course/          the 15 lesson course
    ├── releases/        latest release and downloads
    ├── data/courses.yaml
    ├── assets/          logos, favicon, social image
    └── .overrides/bootstrap/
        ├── home.bxm            the home page layout
        └── assets/             home.css, commandbox.css, commandbox.js
```

## Build locally

You need BoxLang 1.18 or newer and the modules below.

```bash
bx-module install bx-sites bx-image
cd site
boxlang bxSites build                  # writes site/site/
python3 -m http.server -d site/site    # preview at http://localhost:8000
```

## Release version

The latest CommandBox version is one variable in `bxsites.yaml`:

```yaml
variables:
  latestVersion: "7.0.0"
```

Pages read it as `{{ latestVersion }}`, and the home page template reads it from the site config. Change it once and every page, the install steps, the FAQ and the Releases page pick it up on the next build.

## Publishing

`.github/workflows/site.yml` builds the site on every pull request that touches `site/`, and publishes it to the `gh-pages` branch when `development` changes. In the repository settings, set Pages to deploy from the `gh-pages` branch and the custom domain to `commandbox.boxlang.io`.

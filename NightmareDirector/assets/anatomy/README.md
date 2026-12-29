# Director anatomical display geometry

The body below the neck is a real skinned surface derived from the
MakeHuman Community CC0 core body mesh, adult shape targets, and default
weight map, pinned to upstream commit
`a8bc2d54ff0ac92e78ff71431b1023eda42bf482`:
https://github.com/makehumancommunity/makehuman/tree/a8bc2d54ff0ac92e78ff71431b1023eda42bf482/makehuman/data

The mesh and targets explicitly carry CC0 notices; the weight file identifies
its license as CC0. Upstream credits: Data Collection AB, Joel Palmius and
Jonas Hauquier. See https://creativecommons.org/publicdomain/zero/1.0/.

These three compact Godot scripts contain quantized, compressed surface data,
not executable third-party code or photographs. The adult morphs are averaged
across the three supplied ancestry shape sets, with different adult body
proportions and muscle settings. The existing Director rig rest coordinates
are used to fit the geometry and transfer the named skin influences. The
output includes triangles for the solid surface plus a selected subset of
actual source quad edges; the mesh does not render all triangulation edges.

The current Director face/head (including its original rig, blend shapes,
and photo registration) remains in use. Existing garment meshes are shown
when a wardrobe is selected; the new body is shown by default. Selection
and locks remain editor gizmos. Source asset provenance for the original
head and wardrobe remains in the existing third-party notices.

Rebuild from source with Python, numpy and scipy using
`tools/director_anatomy/build_anatomy.py`. Place the pinned `base.obj`,
`default.mhskel`, `default_weights.mhw`, the six
`{african,asian,caucasian}-{female,male}-young.target` files and the four
`universal-{female,male}-young-{maxmuscle-averageweight,averagemuscle-minweight}.target`
files in its sibling `mh-src` directory. The included rest-space rig
landmarks reproduce the fitted body geometry. The origin source retains
its CC0 notice; no network download is performed in the Android app.

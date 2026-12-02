# packages/

In-repo sources that used to be cloned as sibling repositories at build time.

| Directory | Upstream | Current tip |
| --- | --- | --- |
| `sing-box` | Official [SagerNet/sing-box](https://github.com/SagerNet/sing-box) `v1.14.7` plus Matsuri neko hooks (`1.14.7-neko-1`) | `36c518d82febfc36a2ce65ab5557ab14948e9afa` (official tag; neko hooks live in this tree) |
| `libneko` | [MatsuriDayo/libneko](https://github.com/MatsuriDayo/libneko) | `1c47a3af71990a7b2192e03292b4d246c308ef0b` |
| `gomobile` | [MatsuriDayo/gomobile](https://github.com/MatsuriDayo/gomobile) (`master2`) | `17d6af34f6bd6d7e1e428e0c652c8b54a46bda4f` |

Each directory was imported with `git subtree add` **without** `--squash`, so the official and Matsuri commit history is preserved in this repository (see the second parent of the "Add 'packages/...'" merge commits).

Daily work is a normal monorepo: edit files here and open a pull request. To pull upstream later:

```bash
git remote add official-sing-box https://github.com/SagerNet/sing-box.git
git fetch official-sing-box
git subtree merge --prefix=packages/sing-box v1.14.7
```

Re-apply or keep the Matsuri neko hooks after the official merge (DoNotSelectInterface, boxapi, selector callback, geoip:/geosite: paths, VLESS mux flow). Do not follow official 1.15 alpha. Do not copy files in without history.

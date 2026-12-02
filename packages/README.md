# packages/

In-repo sources that used to be cloned as sibling repositories at build time.

| Directory | Upstream | Current tip |
| --- | --- | --- |
| `sing-box` | [MatsuriDayo/sing-box](https://github.com/MatsuriDayo/sing-box) (`1.12.19-neko-1`) | `aed32ee3066cdbc7d471e3e0415c5134088962df` |
| `libneko` | [MatsuriDayo/libneko](https://github.com/MatsuriDayo/libneko) | `1c47a3af71990a7b2192e03292b4d246c308ef0b` |
| `gomobile` | [MatsuriDayo/gomobile](https://github.com/MatsuriDayo/gomobile) (`master2`) | `17d6af34f6bd6d7e1e428e0c652c8b54a46bda4f` |

Each directory was imported with `git subtree add` **without** `--squash`, so the official and Matsuri commit history is preserved in this repository (see the second parent of the "Add 'packages/...'" merge commits).

Daily work is a normal monorepo: edit files here and open a pull request. To pull upstream later:

```bash
git remote add matsuri-sing-box https://github.com/MatsuriDayo/sing-box.git
git fetch matsuri-sing-box
git subtree pull --prefix=packages/sing-box matsuri-sing-box 1.14.x
```

Use the official [SagerNet/sing-box](https://github.com/SagerNet/sing-box) remote the same way when rebasing the neko patches onto a newer official tag. Do not copy files in without history.

fn main() -> anyhow::Result<()> {
    nearby_mesh::runtime::cli(std::env::args().skip(1).collect())
}

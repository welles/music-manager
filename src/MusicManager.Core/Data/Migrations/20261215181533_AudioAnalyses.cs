using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace MusicManager.Core.Data.Migrations
{
    /// <inheritdoc />
    public partial class AudioAnalyses : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "AudioAnalyses",
                columns: table => new
                {
                    SongId = table.Column<string>(type: "TEXT", nullable: false),
                    AudioKey = table.Column<string>(type: "TEXT", nullable: false),
                    Version = table.Column<string>(type: "TEXT", nullable: false),
                    AnalyzedAt = table.Column<long>(type: "INTEGER", nullable: false),
                    Error = table.Column<string>(type: "TEXT", nullable: true),
                    Bpm = table.Column<double>(type: "REAL", nullable: true),
                    Happy = table.Column<double>(type: "REAL", nullable: false),
                    Sad = table.Column<double>(type: "REAL", nullable: false),
                    Relaxed = table.Column<double>(type: "REAL", nullable: false),
                    Aggressive = table.Column<double>(type: "REAL", nullable: false),
                    Party = table.Column<double>(type: "REAL", nullable: false),
                    Danceable = table.Column<double>(type: "REAL", nullable: false),
                    Voice = table.Column<double>(type: "REAL", nullable: false),
                    Acoustic = table.Column<double>(type: "REAL", nullable: false),
                    Electronic = table.Column<double>(type: "REAL", nullable: false),
                    Approachability = table.Column<double>(type: "REAL", nullable: false),
                    Engagement = table.Column<double>(type: "REAL", nullable: false),
                    Genres = table.Column<string>(type: "TEXT", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_AudioAnalyses", x => x.SongId);
                });
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "AudioAnalyses");
        }
    }
}

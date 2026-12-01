using MusicManager.Core.Catalog;

namespace MusicManager.Tests;

public class ArtistLineTests
{
    [Theory]
    [InlineData("A & B", new[] { "A", "B" }, "A • B")]
    [InlineData("A, B & C", new[] { "A", "B", "C" }, "A • B • C")]
    [InlineData("A, B & C feat. D & E", new[] { "A", "B", "C", "D", "E" }, "A • B • C feat. D • E")]
    [InlineData("Simon & Garfunkel", new[] { "Simon & Garfunkel" }, "Simon & Garfunkel")]
    [InlineData("Simon & Garfunkel & X", new[] { "Simon & Garfunkel", "X" }, "Simon & Garfunkel • X")]
    [InlineData("A x B", new[] { "A", "B" }, "A x B")]
    [InlineData("A & B", new[] { "A" }, "A & B")]
    [InlineData("A & Unknown", new[] { "A", "B" }, "A & Unknown")]
    [InlineData(null, new[] { "A", "B" }, "A • B")]
    [InlineData(null, new string[0], null)]
    [InlineData("a & B", new[] { "A", "B" }, "a • B")]
    [InlineData("Ed, Edd & Eddy", new[] { "Ed", "Edd", "Eddy" }, "Ed • Edd • Eddy")]
    [InlineData("B & A", new[] { "A", "B" }, "B & A")]
    public void Formats(string? display, string[] names, string? expected) => Assert.Equal(expected, ArtistLine.Format(display, names));
}

using MovoDesk.Core;
using Xunit;

namespace MovoDesk.Core.Tests;

public sealed class CoreScaffoldTests
{
    [Fact]
    public void SessionState_IncludesAuthenticatedState()
    {
        Assert.True(Enum.IsDefined(SessionState.Authenticated));
        Assert.True(Enum.IsDefined(SessionState.Closed));
    }
}

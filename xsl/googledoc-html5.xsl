<?xml version="1.0" encoding="UTF-8"?>
<!--
  HTML5 overrides for the googledoc transtype. Each template applies only when
  build.xml sets googledoc.draft.style, so other HTML5 builds are unchanged.
-->
<xsl:stylesheet version="2.0"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                exclude-result-prefixes="xs">

  <xsl:param name="googledoc.draft.style" select="''"/>

  <!--
    A draft comment becomes an inline span with its fields as attributes. DITA-OT's own
    output puts a div inside the paragraph, which splits the paragraph in two, and packs
    author, disposition, and time into one label. The plugin turns the span into a Google
    Docs comment.
  -->
  <xsl:template match="*[contains(@class, ' topic/draft-comment ')]">
    <xsl:choose>
      <xsl:when test="$googledoc.draft.style = 'comments' and $DRAFT = 'yes'">
        <span class="googledoc-draft-comment">
          <xsl:if test="@author">
            <xsl:attribute name="data-author" select="@author"/>
          </xsl:if>
          <xsl:if test="@time">
            <xsl:attribute name="data-time" select="@time"/>
          </xsl:if>
          <xsl:if test="@disposition">
            <xsl:attribute name="data-disposition" select="@disposition"/>
          </xsl:if>
          <xsl:apply-templates mode="googledoc-comment-text"/>
        </span>
      </xsl:when>
      <xsl:otherwise>
        <xsl:next-match/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Comment text is plain text. Each block inside the comment starts a new line. -->
  <xsl:template match="text()" mode="googledoc-comment-text">
    <xsl:value-of select="."/>
  </xsl:template>

  <xsl:template match="*" mode="googledoc-comment-text">
    <xsl:apply-templates mode="googledoc-comment-text"/>
  </xsl:template>

  <xsl:template mode="googledoc-comment-text" match="
      *[contains(@class, ' topic/p ') or contains(@class, ' topic/li ')
        or contains(@class, ' topic/lq ') or contains(@class, ' topic/pre ')
        or contains(@class, ' topic/note ') or contains(@class, ' topic/dt ')
        or contains(@class, ' topic/dd ')]">
    <xsl:if test="preceding-sibling::node()[normalize-space()]">
      <br/>
    </xsl:if>
    <xsl:apply-templates mode="googledoc-comment-text"/>
  </xsl:template>

</xsl:stylesheet>
